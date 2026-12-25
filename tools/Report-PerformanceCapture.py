#!/usr/bin/env python3
"""Summarize a completed 1122 performance run without relaunching Minecraft."""
import argparse
from bisect import bisect_left
import collections
from contextlib import closing
import csv
import datetime as dt
import io
import json
import math
import re
import sqlite3
import subprocess
import tempfile
from pathlib import Path
from time import monotonic

from capture_artifacts import read_json
from privacy import redact, redact_text
from frame_timing import MAX_LIMIT_NS, P95_LIMIT_NS, interpolated_percentile
EXPECTED_INTERVALS = 1407
FRAME_TRACE_THRESHOLD_NS = 16_666_667  # ComponentTiming.traceFrame
JFR_STACK_DEPTH = 64
JFR_EXPORT_TIMEOUT_SECONDS = 180
LIGHTING_EVENT = "mcvulkanrt.LightingFrameTiming"
CPU_FRAME_EVENT = "mcvulkanrt.CpuFrameTimeline"
GL_FRAME_EVENT = "mcvulkanrt.GlFrameTimeline"
DRY_UPLOAD_EVENT = "mcvulkanrt.DrySurfaceUpload"
CPU_PHASES = ("configure", "acquire", "extract", "render", "blit", "submit", "fence", "present", "swap", "limit")
SCHEDULED_TIMESTAMPS = ("outputOffered", "displayWaitStart", "displayWaitEnd")
COMMIT_WARNING_BYTES = 10_000_000_000
VTUNE_TIMESTAMP_PRECISION_SECONDS = 1
VTUNE_WINDOWS_ACCESS_VIOLATION_EXIT = -1073741819
VTUNE_SUMMARY_TIME_PRECISION_SECONDS = 0.001
# VTune 2026.6 dicer schema for finalized user-mode Hotspots results.
VTUNE_DICER_SCHEMA = (9, 272)
VTUNE_DICER_TICKS_PER_SECOND = 10_000_000_000
VTUNE_HOTSPOT_LIMIT = 20
VTUNE_HOTSPOT_COLUMNS = ("Function", "Module", "CPU Time", "CPU Time:Spin Time")

# Aggregate the bounded timeline first, then resolve the sampled callsites.
# bottom_user_cs and type_cs implement this schema's top-system and spin attribution.
VTUNE_DICER_HOTSPOTS = """
    WITH window_samples AS MATERIALIZED (
        SELECT attr, sum(duration) AS duration, sum(count) AS samples
        FROM cpu_data
        WHERE start_tsc >= :begin AND end_tsc < :end
        GROUP BY attr
    ), attributed AS (
        SELECT coalesce(f.name, '[Outside any known module]') AS function,
               coalesce(m.bin_name, '[Unknown]') AS module,
               w.duration, w.samples, ft.name = '%Sync' AS spin
        FROM window_samples w
        LEFT JOIN dd_sample s ON s.rowid = w.attr
        LEFT JOIN dd_callsite cs ON cs.rowid = s.callsite
        LEFT JOIN dd_callsite user_cs ON user_cs.rowid = cs.bottom_user_cs
        LEFT JOIN dd_code_location l ON l.rowid = user_cs.code_loc
        LEFT JOIN dd_function_range r ON r.rowid = l.func_range
        LEFT JOIN dd_function_instance i ON i.rowid = r.func_inst
        LEFT JOIN dd_function f ON f.rowid = i.function
        LEFT JOIN dd_module_segment seg ON seg.rowid = i.mod_seg
        LEFT JOIN dd_module_file m ON m.rowid = seg.mod_file
        LEFT JOIN dd_callsite type_cs ON type_cs.rowid = cs.type_cs
        LEFT JOIN dd_code_location tl ON tl.rowid = type_cs.code_loc
        LEFT JOIN dd_function_range tr ON tr.rowid = tl.func_range
        LEFT JOIN dd_function_instance ti ON ti.rowid = tr.func_inst
        LEFT JOIN dd_function tf ON tf.rowid = ti.function
        LEFT JOIN dd_function_type ft ON ft.rowid = tf.type
    ), hotspots AS (
        SELECT function, module, sum(duration) AS cpu,
               sum(CASE WHEN spin THEN duration ELSE 0 END) AS spin, sum(samples) AS samples
        FROM attributed GROUP BY function, module
    )
    SELECT function, module, cpu, spin, sum(cpu) OVER (), sum(samples) OVER ()
    FROM hotspots ORDER BY cpu DESC, module, function LIMIT :limit
"""


def write_report(path, text):
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as stream:
        temp = Path(stream.name)
        stream.write(text if path.suffix == '.json' else redact_text(text))
    try:
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


def utc_timestamp(value):
    stamp = dt.datetime.fromisoformat(value.replace("Z", "+00:00"))
    if stamp.utcoffset() != dt.timedelta(0):
        raise ValueError(f"Expected a UTC timestamp: {value}")
    return stamp


def read_csv(path):
    with path.open(encoding="utf-8-sig", newline="") as stream:
        return list(csv.DictReader(stream))


def percentile(sorted_values, p):
    return sorted_values[max(0, math.ceil(len(sorted_values) * p) - 1)]


def frame_intervals(path, combined=False):
    rows = read_csv(path)
    intervals = ([round(float(r["interval_ms"]) * 1e6) for r in rows] if combined
                 else [int(r["intervalNs"]) for r in rows])
    if not intervals:
        raise ValueError(f"No frame intervals: {path}")
    first = 0 if combined else 1
    if any(v <= 0 for v in intervals) or any(int(row["frame"]) != index for index, row in enumerate(rows, first)):
        raise ValueError(f"Frame intervals must be positive with contiguous frame numbers starting at {first}: {path}")
    return intervals


def frame_metrics(intervals):
    values = [interval / 1e6 for interval in intervals]
    ordered_ns = sorted(intervals)
    p95_ns = interpolated_percentile(ordered_ns, 95)
    mean = sum(values) / len(values)
    variance = sum((v - mean) ** 2 for v in values) / len(values)
    tail_count = max(1, math.ceil(len(values) * .01))
    tail_mean = sum(ns / 1e6 for ns in ordered_ns[-tail_count:]) / tail_count
    longest = streak = over25 = 0
    for value in values:
        if value > 25:
            over25 += 1
            streak += 1
            longest = max(longest, streak)
        else:
            streak = 0
    return {
        "frames": len(values), "averageFps": 1000 / mean, "meanMs": mean,
        "stddevMs": math.sqrt(variance), "varianceMs2": variance,
        "p50Ms": interpolated_percentile(ordered_ns, 50) / 1e6, "p95Ms": p95_ns / 1e6,
        "p99Ms": interpolated_percentile(ordered_ns, 99) / 1e6, "maxMs": ordered_ns[-1] / 1e6,
        "over10ms": sum(ns > P95_LIMIT_NS for ns in intervals),
        "over16_67ms": sum(ns > MAX_LIMIT_NS for ns in intervals),
        "overBudgetMs": sum(max(0, ns - MAX_LIMIT_NS) for ns in intervals) / 1e6,
        "passesTimingLimits": p95_ns <= P95_LIMIT_NS and ordered_ns[-1] <= MAX_LIMIT_NS,
        "over25ms": over25, "longestOver25ms": longest,
        "onePercentLowFps": 1000 / tail_mean,
    }


def memory_metrics(suite):
    process_report = read_json(suite / "process-result.json")
    result = process_report["Process"]
    rows = read_csv(suite / "memory.csv")
    if not rows:
        raise ValueError(f"No process-tree memory samples: {suite}")
    grouped = collections.defaultdict(list)
    for row in rows:
        grouped[row["utc"]].append(row)
    peak_private = peak_working = 0
    for group in grouped.values():
        peak_private = max(peak_private, sum(int(r["private_bytes"]) for r in group))
        peak_working = max(peak_working, sum(int(r["working_set_bytes"]) for r in group))
    return {
        "peakCommitGB": int(result["PeakJobCommitBytes"]) / 1e9,
        "commitExceeded10GB": int(result["PeakJobCommitBytes"]) > COMMIT_WARNING_BYTES,
        "jobCommitLimitBytes": int(result["JobCommitLimitBytes"]),
        "processStatus": process_report["Status"], "exitCode": result["ExitCode"], "timedOut": result["TimedOut"],
        "peakPrivateGiB": peak_private / 1024**3,
        "peakWorkingSetGiB": peak_working / 1024**3,
        "elapsedSeconds": float(result["ElapsedSeconds"]),
    }


def top(counter, limit=15):
    return [{"site": key, "value": value} for key, value in counter.most_common(limit)]


def duration_seconds(value):
    if isinstance(value, dict):
        return float(value.get("seconds", 0)) + float(value.get("nanos", 0)) / 1e9
    if isinstance(value, (int, float)):
        return float(value) / 1e9
    if isinstance(value, str):
        match = re.fullmatch(r"PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?", value)
        if match:
            return float(match[1] or 0) * 3600 + float(match[2] or 0) * 60 + float(match[3] or 0)
    return 0.0


def jfr_event_stream(exported):
    # jfr print --json writes one recording.events array. Keep at most one event and a read buffer.
    decoder = json.JSONDecoder()
    with exported.open(encoding="utf-8-sig") as stream:
        chunk_size = 128 * 1024
        buffer = stream.read(chunk_size)
        header = re.match(r'\s*\{\s*"recording"\s*:\s*\{\s*"events"\s*:\s*\[', buffer)
        if not header:
            raise ValueError("Missing JFR recording.events array")
        buffer = buffer[header.end():]
        first = True
        while True:
            buffer = buffer.lstrip() or stream.read(chunk_size).lstrip()
            if buffer.startswith("]"):
                if not re.fullmatch(r"\]\s*\}\s*\}\s*", buffer + stream.read(chunk_size)) or stream.read(1):
                    raise ValueError("Invalid end of JFR export")
                return
            if not first:
                if not buffer.startswith(","):
                    raise ValueError("Missing JFR event separator or truncated export")
                buffer = buffer[1:].lstrip()
            first = False
            while True:
                try:
                    event, end = decoder.raw_decode(buffer)
                    break
                except json.JSONDecodeError:
                    chunk = stream.read(chunk_size)
                    if not chunk or len(buffer) > 16 * 1024 * 1024:
                        raise ValueError("Truncated or malformed JFR event in export") from None
                    buffer = (buffer + chunk).lstrip()
            yield event
            buffer = buffer[end:]


def exported_jfr_events(jfr_path, jfr_exe, capture):
    event_names = ",".join(("jdk.ExecutionSample", "jdk.NativeMethodSample", "jdk.ObjectAllocationSample",
                            "jdk.ThreadPark", "jdk.JavaMonitorEnter", "jdk.GCPhasePause", LIGHTING_EVENT,
                            CPU_FRAME_EVENT, GL_FRAME_EVENT, DRY_UPLOAD_EVENT))
    with tempfile.TemporaryDirectory(prefix="jfr-export-", dir=capture) as temp:
        exported = Path(temp) / "events.json"
        try:
            with exported.open("w", encoding="utf-8") as output:
                proc = subprocess.run([jfr_exe, "print", "--json", "--events", event_names,
                                       "--stack-depth", str(JFR_STACK_DEPTH), str(jfr_path)],
                                      stdout=output, stderr=subprocess.PIPE, encoding="utf-8", errors="replace",
                                      timeout=JFR_EXPORT_TIMEOUT_SECONDS)
        except subprocess.TimeoutExpired as error:
            raise RuntimeError(f"JFR export timed out after {JFR_EXPORT_TIMEOUT_SECONDS}s: {jfr_path}") from error
        if proc.returncode:
            raise RuntimeError(f"JFR export exited {proc.returncode}: {proc.stderr[-2000:].strip()}")
        yield from jfr_event_stream(exported)


def lighting_frame_ns(values):
    """Measured intervals for one presented sequence. An unset Java long is zero."""
    durations = {}

    def interval(label, left, right):
        start, end = values.get(left), values.get(right)
        if start and end and start <= end:
            durations[label] = end - start
            return start, end

    interval("Prepare scene", "prepareStart", "enqueued")
    interval("Worker queue", "enqueued", "workerStart")
    interval("Worker scene update", "workerStart", "submitStart")
    submit = interval("Native submit", "submitStart", "submitEnd")
    interval("Acquire and handoff", "submitEnd", "acquired")
    interval("Render work before wait", "enqueued", "waitStart")
    early = interval("Render wait", "waitStart", "waitEnd")
    interval("Composite", "compositeStart", "compositeEnd")
    display = interval("Display commit wait", "displayWaitStart", "displayWaitEnd")
    interval("Output offer to display wait", "outputOffered", "displayWaitStart")

    def overlap(a, b):
        return max(0, min(a[1], b[1]) - max(a[0], b[0]))

    if submit and early:
        durations["Native submit inside render wait"] = overlap(submit, early)
    if submit and display:
        durations["Native submit inside display wait"] = overlap(submit, display)
    offered = values.get("outputOffered")
    tail = None
    if submit and offered:
        # Clip the lead to the submit itself, including zero when the offer was late.
        tail = min(max(offered, submit[0]), submit[1]), submit[1]
        durations["Native submit after output offer"] = tail[1] - tail[0]

    # Old events predate display commit. On the synchronous path the new fields are all zero.
    # A partial scheduled event cannot supply the full wait union.
    legacy = all(field not in values for field in SCHEDULED_TIMESTAMPS)
    synchronous = all(values.get(field) == 0 for field in SCHEDULED_TIMESTAMPS)
    if not early or not (display or legacy or synchronous):
        return durations
    waits = [early]
    if display:
        first, second = sorted((early, display))
        if first[1] >= second[0]:
            waits = [(first[0], max(first[1], second[1]))]
        else:
            waits = [first, second]
    durations["Render and display wait union"] = sum(end - start for start, end in waits)
    if submit:
        durations["Native submit inside wait union"] = sum(overlap(submit, wait) for wait in waits)
    if tail:
        durations["Post-offer submit outside waits"] = tail[1] - tail[0] - sum(overlap(tail, wait) for wait in waits)
    return durations


def native_gpu_by_sequence(path):
    scopes = collections.defaultdict(list)
    with path.open(encoding='utf-8-sig', newline='') as stream:
        for row in csv.DictReader(line for line in stream if not line.startswith('#')):
            if row['status'] != 'complete' or int(row['sequence']) <= 0:
                continue
            value = float(row['duration_ms'])
            if math.isfinite(value) and value >= 0:
                scopes[int(row['sequence'])].append(dict(name=row['name'], queue=row['queue'], ms=value))
    return {sequence: sorted(rows, key=lambda row: -row['ms'])[:5] for sequence, rows in scopes.items()}


def cpu_frame_diagnostics(frame_rows, intervals, timelines, uploads, lighting, gpu, limit=12):
    if not frame_rows or 'monotonic_ns' not in frame_rows[0]:
        return {"available": False, "reason": "The frame CSV has no monotonic timestamps"}
    if not timelines:
        return {"available": False, "reason": "JFR has no CPU frame timeline events in the route window"}
    stops = [int(row['monotonic_ns']) for row in frame_rows]
    if any(a >= b for a, b in zip(stops, stops[1:])):
        raise ValueError("Frame CSV monotonic timestamps must be strictly increasing")

    by_frame = collections.defaultdict(list)
    for timeline in timelines:
        stamp = timeline['cpuEnd']
        index = bisect_left(stops, stamp)
        if timeline['cpuStart'] <= stamp and index < len(stops) and stops[index] - intervals[index] < stamp <= stops[index]:
            by_frame[index].append(timeline)

    uploads_by_thread = collections.defaultdict(list)
    for event in uploads:
        if 0 < event['startNs'] <= event['endNs']:
            uploads_by_thread[event['threadId']].append(event)
    for events in uploads_by_thread.values():
        events.sort(key=lambda event: event['startNs'])

    def interval_ms(values, left, right):
        start, end = values.get(left, 0), values.get(right, 0)
        return (end - start) / 1e6 if 0 < start <= end else None

    coverage = dict.fromkeys(CPU_PHASES, 0)
    incomplete = collections.Counter()
    tail = []
    tail_indices = sorted(range(len(stops)), key=lambda i: (-intervals[i], i))[:limit]
    for index in sorted(set(by_frame) | set(tail_indices)):
        matches = by_frame[index]
        row = dict(frame=int(frame_rows[index]['frame']), intervalMs=intervals[index] / 1e6, matches=len(matches))
        if len(matches) == 1:
            timeline = matches[0]
            frame_start, frame_end = timeline['cpuStart'], timeline['cpuEnd']
            phases = {}
            for label in CPU_PHASES:
                begin, end = timeline.get(label + 'Start', 0), timeline.get(label + 'End', 0)
                if frame_start <= begin <= end <= frame_end and begin != 0:
                    phases[label] = (end - begin) / 1e6
                    coverage[label] += 1
                elif begin or end:
                    incomplete[label] += 1
            if index in tail_indices:
                sequence = timeline['sequence'] or None
                previous = by_frame.get(index - 1, [])
                previous_sequence = previous[0]['sequence'] if len(previous) == 1 else 0
                gl = gpu.get(sequence, {})
                previous_gl = gpu.get(previous_sequence, {})
                row.update(sequence=sequence, previousSequence=previous_sequence or None, phasesMs=phases,
                           renderFrameMs=interval_ms(timeline, 'cpuStart', 'cpuEnd'),
                           beforeRenderFrameMs=(frame_start - (stops[index] - intervals[index])) / 1e6,
                           afterRenderFrameMs=(stops[index] - frame_end) / 1e6,
                           dryUploads=[dict(operation=e['operation'], slot=e['slot'], success=e['success'],
                                            ms=interval_ms(e, 'startNs', 'endNs'), offsetMs=(e['startNs'] - frame_start) / 1e6)
                                       for e in uploads_by_thread[timeline['threadId']]
                                       if timeline['threadId'] is not None
                                       if frame_start <= e['startNs'] <= e['endNs'] <= frame_end],
                           lightingMs={k: v / 1e6 for k, v in lighting_frame_ns(lighting.get(sequence, {})).items()},
                           glGpuMs=interval_ms(gl, 'gpuStart', 'gpuEnd'),
                           previousGlGpuMs=interval_ms(previous_gl, 'gpuStart', 'gpuEnd'),
                           glGpuReadyMs=interval_ms(gl, 'gpuBeforeReady', 'gpuAfterReady'),
                           previousGlGpuReadyMs=interval_ms(previous_gl, 'gpuBeforeReady', 'gpuAfterReady'),
                           previousGlGpuAfterSubmitMs=interval_ms(previous_gl, 'gpuAfterSubmit', 'gpuEnd'))
        if index in tail_indices:
            tail.append(row)
    tail.sort(key=lambda row: (-row['intervalMs'], row['frame']))
    return dict(available=True, samples=len(timelines), frames=len(stops),
                matchedFrames=sum(len(items) == 1 for items in by_frame.values()),
                ambiguousFrames=sum(len(items) > 1 for items in by_frame.values()),
                unmatchedSamples=len(timelines) - sum(map(len, by_frame.values())),
                coverage=coverage, incomplete=dict(incomplete), tail=tail)


def jfr_metrics(jfr_path, jfr_exe, capture, start, end, frame_rows=None, intervals=None):
    cpu, native, allocations, parks, monitors, callers = (collections.Counter() for _ in range(6))
    cpu_stacks = collections.defaultdict(collections.Counter)
    cpu_source_lines = collections.defaultdict(collections.Counter)
    allocation_stacks = collections.defaultdict(collections.Counter)
    counts = collections.Counter()
    gc_pause = 0.0
    first_sample = last_sample = None
    frame_path = collections.defaultdict(list)
    presented = 0
    lighting_fields = {name: {"present": 0, "nonzero": 0} for name in SCHEDULED_TIMESTAMPS}
    timelines, uploads, lighting, gpu = [], [], {}, {}

    def frame_site(frame):
        method = frame.get("method", {})
        owner = method.get("type", {}).get("name", "?").replace("/", ".")
        return f"{owner}.{method.get('name', '?')}"

    for event in exported_jfr_events(jfr_path, jfr_exe, capture):
        values = event.get("values", {})
        timestamp = values.get("startTime")
        if not timestamp:
            continue
        stamp = dt.datetime.fromisoformat(timestamp.replace("Z", "+00:00"))
        kind = event["type"]
        if kind == GL_FRAME_EVENT and values.get('sequence', 0) > 0:
            # The GPU event is committed after a delayed query readback, possibly after the route.
            gpu[values['sequence']] = values
        if kind in ("jdk.ExecutionSample", "jdk.NativeMethodSample", "jdk.ObjectAllocationSample"):
            first_sample = min(first_sample, stamp) if first_sample else stamp
            last_sample = max(last_sample, stamp) if last_sample else stamp
        duration = duration_seconds(values.get("duration"))
        if duration > 0:
            duration = (min(end, stamp + dt.timedelta(seconds=duration)) - max(start, stamp)).total_seconds()
            if duration <= 0:
                continue
        elif not start <= stamp < end:
            continue
        counts[kind] += 1
        if kind == LIGHTING_EVENT and values["presented"]:
            presented += 1
            if values.get('sequence', 0) > 0:
                lighting[values['sequence']] = values
            for name, coverage in lighting_fields.items():
                coverage["present"] += name in values
                coverage["nonzero"] += bool(values.get(name))
            for label, nanos in lighting_frame_ns(values).items():
                frame_path[label].append(nanos / 1e6)
        elif kind in (CPU_FRAME_EVENT, DRY_UPLOAD_EVENT):
            thread_id = (values.get('eventThread') or {}).get('javaThreadId')
            (timelines if kind == CPU_FRAME_EVENT else uploads).append(dict(values, threadId=thread_id))
        frames = (values.get("stackTrace") or {}).get("frames") or []
        site = frame_site(frames[0]) if frames else "[no stack]"
        if kind == "jdk.ExecutionSample":
            cpu[site] += 1
            line = frames[0].get("lineNumber") if frames else None
            cpu_source_lines[site][str(line) if line and line > 0 else "unknown"] += 1
            caller = next((frame_site(frame) for frame in frames[1:] if frame_site(frame) != site), None)
            if caller:
                callers[f"{site} <- {caller}"] += 1
            cpu_stacks[site][" > ".join(frame_site(frame) for frame in frames) or "[no stack]"] += 1
        elif kind == "jdk.NativeMethodSample":
            native[site] += 1
        elif kind == "jdk.ObjectAllocationSample":
            weight = int(values.get("weight", 0))
            allocations[site] += weight
            allocation_stacks[site][" > ".join(frame_site(frame) for frame in frames) or "[no stack]"] += weight
        elif kind == "jdk.ThreadPark":
            parks[site] += duration
        elif kind == "jdk.JavaMonitorEnter":
            monitors[site] += duration
        elif kind == "jdk.GCPhasePause":
            gc_pause += duration
    return {
        "windowStartUtc": start.isoformat(), "windowEndUtc": end.isoformat(),
        "windowSeconds": (end - start).total_seconds(), "eventCounts": dict(counts),
        "recordingBytes": jfr_path.stat().st_size, "exportStackDepth": JFR_STACK_DEPTH,
        "lightingPresentedFrames": presented, "lightingTimestampFrames": lighting_fields,
        "cpuFrameDiagnostics": cpu_frame_diagnostics(frame_rows, intervals, timelines, uploads, lighting, gpu),
        "framePathMs": {name: {"frames":len(times), "mean":sum(times)/len(times), "p95":percentile(sorted(times), .95)}
                        for name, times in frame_path.items()},
        "samplesBracketWindow": bool(first_sample and first_sample <= start and last_sample >= end),
        "firstSampleUtc": first_sample.astimezone(dt.timezone.utc).isoformat() if first_sample else None,
        "lastSampleUtc": last_sample.astimezone(dt.timezone.utc).isoformat() if last_sample else None,
        "cpuSamplesTop": top(cpu), "nativeSamplesTop": top(native),
        "cpuCallersTop": top(callers),
        "cpuSourceLinesBySite": {site: top(cpu_source_lines[site]) for site, _ in cpu.most_common(5)},
        "sampledAllocationWeightBytes": sum(allocations.values()),
        "cpuStacksBySite": {site: top(cpu_stacks[site], 10) for site, _ in cpu.most_common(5)},
        "allocationStacksBySite": {site: top(allocation_stacks[site], 10) for site, _ in allocations.most_common(5)},
        "allocationBytesTop": top(allocations), "threadParkSecondsTop": top(parks),
        "monitorWaitSecondsTop": top(monitors), "gcPauseSeconds": gc_pause,
    }


def route_window(log_path, marker="WATER_SWEEP_TIMING_WINDOW"):
    log = log_path.read_text(encoding="utf-8", errors="replace")
    markers = re.findall(rf"{re.escape(marker)}_(BEGIN|END) utc=([^\s]+)", log)
    if [kind for kind, _ in markers] != ["BEGIN", "END"]:
        raise ValueError(f"Expected one ordered pair of {marker} markers")
    start, end = (utc_timestamp(stamp) for _, stamp in markers)
    if end <= start:
        raise ValueError(f"Invalid {marker} markers")
    return start, end


def vtune_dicer_hotspots(path, start_ms, end_ms, elapsed_seconds, target_pid, timeout_seconds,
                        *, recovery_bounds_ms=None, summary_cpu_seconds=None):
    if not path.is_file():
        raise ValueError(f"Finalized VTune database is missing: {path}")
    deadline = monotonic() + timeout_seconds
    try:
        with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True, timeout=1)) as db:
            db.set_progress_handler(lambda: monotonic() >= deadline, 10_000)
            context = dict(db.execute("SELECT key, value FROM dd_context_value"))
            schema = (context.get("__internal@internalSchemaMinor@version"),
                      context.get("__internal@schemaMinor@version"))
            if (schema != VTUNE_DICER_SCHEMA or context.get("appRunsCount") != 1
                    or context.get("calleeAttributionMode") != "topSystem"
                    or context.get("loopAttributionMode") != "function"):
                raise ValueError(f"Unsupported VTune dicer schema or attribution mode ({schema})")
            if target_pid is not None and context.get("scPids") != str(target_pid):
                raise ValueError("VTune database target PID differs from the collector record")
            timeline = db.execute("SELECT start_tsc, end_tsc FROM global_elapsed_time_data LIMIT 2").fetchall()
            if len(timeline) != 1:
                raise ValueError("Expected a single VTune collection timeline")
            origin, end = timeline[0]
            ticks = VTUNE_DICER_TICKS_PER_SECOND
            ticks_per_ms = ticks // 1000
            if (origin != context.get("collectionStartTsc") or end <= origin
                    or abs((end - origin) / ticks - elapsed_seconds) > VTUNE_SUMMARY_TIME_PRECISION_SECONDS):
                raise ValueError("VTune database timeline does not match collection summary")
            if end_ms * ticks_per_ms > end - origin:
                raise ValueError("VTune database timeline ends before the requested steady slice")
            if recovery_bounds_ms is not None:
                if db.execute("PRAGMA integrity_check(1)").fetchone() != ("ok",):
                    raise ValueError("VTune database failed SQLite integrity check")
                # The summary includes buckets overlapping the collection, but not preroll.
                first, last, duration = db.execute("""
                    SELECT min(start_tsc), max(end_tsc), sum(duration) FROM cpu_data
                    WHERE end_tsc > ? AND start_tsc < ?
                """, (origin, end)).fetchone()
                lower, upper = (origin + offset * ticks_per_ms for offset in recovery_bounds_ms)
                if first is None or max(first, origin) > lower or min(last, end) < upper:
                    raise ValueError("VTune CPU sample timeline does not bracket the formal window with the UTC clock guard")
                if (duration is None or duration <= 0
                        or abs(duration / ticks - summary_cpu_seconds) > VTUNE_SUMMARY_TIME_PRECISION_SECONDS):
                    raise ValueError("VTune database CPU time does not match collection summary")
            rows = db.execute(VTUNE_DICER_HOTSPOTS, {
                "begin": origin + start_ms * ticks_per_ms,
                "end": origin + end_ms * ticks_per_ms,
                "limit": VTUNE_HOTSPOT_LIMIT,
            }).fetchall()
    except sqlite3.Error as error:
        if monotonic() >= deadline:
            raise ValueError(f"VTune database query timed out after {timeout_seconds}s") from error
        raise ValueError(f"VTune database read failed: {error}") from error
    if not rows or rows[0][4] <= 0 or rows[0][5] <= 0:
        raise ValueError("No CPU samples inside the VTune steady slice")
    buffer = io.StringIO(newline="")
    writer = csv.writer(buffer, lineterminator="\n")
    writer.writerow(VTUNE_HOTSPOT_COLUMNS)
    writer.writerows((function, module, f"{cpu / ticks:.6f}", f"{spin / ticks:.6f}")
                     for function, module, cpu, spin, _, _ in rows)
    return buffer.getvalue(), {"sampleCount": rows[0][5], "totalCpuSeconds": rows[0][4] / ticks}


def vtune_cli_hotspots(executable, result_dir, start_ms, end_ms, timeout_seconds):
    if not Path(executable).is_file():
        raise ValueError("VTune executable missing; cannot export route hotspots")
    proc = subprocess.run([executable, "-report", "hotspots", "-r", str(result_dir),
                           "-time-filter", f"{start_ms / 1000:.3f}:{end_ms / 1000:.3f}",
                           "-format", "csv", "-csv-delimiter", "comma", "-group-by", "function",
                           "-limit", str(VTUNE_HOTSPOT_LIMIT)],
                          capture_output=True, encoding="utf-8", errors="replace", timeout=timeout_seconds)
    if proc.returncode:
        raise ValueError(f"VTune report exited {proc.returncode}: {proc.stderr[-2000:].strip()}")
    return proc.stdout, {}


def vtune_window(capture, executable, begin, finish, timeout_seconds, capture_status, *, cli_report=False):
    status = capture_status or {}
    result = {"valid": False, "collectorStatus": status.get("vtuneStatus"),
              "collectorExitCode": status.get("vtuneExitCode"), "coverageStatus": "unavailable",
              "attachRequestedUtc": status.get("vtuneAttachRequestedUtc"), "attachTrigger": status.get("vtuneAttachTrigger"),
              "formalStartUtc": begin.isoformat(), "formalEndUtc": finish.isoformat()}
    collector = (result["collectorStatus"], result["collectorExitCode"])
    collector_failure = f"VTune collector status={result['collectorStatus']}, exit={result['collectorExitCode']}"
    recovering = collector == ("failed", VTUNE_WINDOWS_ACCESS_VIOLATION_EXIT)
    if capture_status is not None and collector != ("completed", 0) and not recovering:
        return dict(result, reason=collector_failure)

    def unavailable(reason):
        return dict(result, reason=f"{collector_failure}; {reason}" if recovering else reason)

    output = capture / "vtune-hotspots.stdout.log"
    result_dir = capture / "vtune-hotspots"
    if not output.is_file() or not result_dir.is_dir():
        return unavailable("No VTune hotspots result")
    target_pid = status.get("vtuneTargetPid")
    recovery = {}
    try:
        text = output.read_text(encoding="utf-8", errors="replace")
        if recovering:
            if cli_report:
                return unavailable("Recovery requires database validation; omit --vtune-cli-report")
            if type(target_pid) is not int or target_pid <= 0:
                return unavailable("VTune recovery requires a recorded target PID")
            progress = (capture / "vtune-hotspots.stderr.log").read_text(encoding="utf-8", errors="replace")
            if not re.search(r"^vtune: Executing actions\s+100 % done\s*$", progress, re.MULTILINE):
                return unavailable("VTune finalization and summary completion were not logged")
            if re.search(r"^vtune: Error:", progress, re.MULTILINE):
                return unavailable("VTune logged an error; see vtune-hotspots.stderr.log")
            if not re.search(r"^    Paused Time:[ \t]*0(?:\.0+)?s[ \t]*$", text, re.MULTILINE):
                return unavailable("VTune summary does not confirm uninterrupted sampling")
            summary_cpu = re.search(r"^    CPU Time:[ \t]*(\d+(?:\.\d+)?)s[ \t]*$", text, re.MULTILINE)
            if not summary_cpu or not 0 < float(summary_cpu[1]) < math.inf:
                return unavailable("VTune summary CPU time is missing or invalid")
            recovery["summary_cpu_seconds"] = float(summary_cpu[1])
    except OSError as error:
        return unavailable(f"VTune logs: {error}")
    timestamps = re.findall(r"Collection (start|stop) time:\s*(\d{2}:\d{2}:\d{2} \d{2}/\d{2}/\d{4}) UTC", text)
    if [label for label, _ in timestamps] != ["start", "stop"]:
        return unavailable("Expected one ordered pair of VTune UTC start/stop timestamps")
    try:
        start, stop = (dt.datetime.strptime(stamp, "%H:%M:%S %d/%m/%Y").replace(tzinfo=dt.timezone.utc)
                       for _, stamp in timestamps)
    except ValueError as error:
        return unavailable(f"Invalid VTune UTC start/stop timestamps: {error}")
    if stop <= start:
        return unavailable("VTune collection UTC timestamps are out of order")
    overlap = max(0.0, (min(finish, stop) - max(begin, start)).total_seconds())
    missing_start = min((finish - begin).total_seconds(), max(0.0, (start - begin).total_seconds()))
    missing_end = min((finish - begin).total_seconds(), max(0.0, (finish - stop).total_seconds()))
    result.update(startUtc=start.isoformat(), stopUtc=stop.isoformat(), windowCoverageSeconds=overlap,
                  missingStartSeconds=missing_start, missingEndSeconds=missing_end)
    # VTune's summary prints timestamps with one-second precision.
    if overlap == 0 or missing_start + missing_end > (0 if recovering else VTUNE_TIMESTAMP_PRECISION_SECONDS):
        result["coverageStatus"] = "partial" if overlap else "none"
        return unavailable(f"VTune did not cover the formal route timing window (missing {missing_start:.3f}s at start and {missing_end:.3f}s at end)")
    if not recovering:
        result["coverageStatus"] = "covered"
    elapsed = re.search(r"^Elapsed Time:\s*(\d+(?:\.\d+)?)s\s*$", text, re.MULTILINE)
    if not elapsed:
        return unavailable("VTune collection elapsed time is missing")
    elapsed_seconds = float(elapsed[1])
    # The printed UTC clock has no fractional seconds. Trim both edges so even
    # the maximum origin error cannot introduce warmup or shutdown samples.
    guard = VTUNE_TIMESTAMP_PRECISION_SECONDS
    begin_offset = (begin - start).total_seconds()
    if recovering:
        # Also prove coverage in the opposite direction: the sample stream must
        # bracket the full window for any origin allowed by the printed clock.
        recovery["recovery_bounds_ms"] = (math.floor((begin_offset - guard) * 1000),
                                          math.ceil(((finish - start).total_seconds() + guard) * 1000))
    start_ms = max(0, math.ceil((begin_offset + guard) * 1000))
    end_ms = math.floor(min(elapsed_seconds, (min(finish, stop) - start).total_seconds() - guard) * 1000)
    if end_ms <= start_ms:
        return unavailable("No steady VTune interval remains after guarding UTC precision")
    result.update(reportMethod="vtune-cli" if cli_report else "dicer-sqlite",
                  clockGuardSeconds=guard, reportStartOffsetSeconds=start_ms / 1000,
                  reportEndOffsetSeconds=end_ms / 1000, reportWindowSeconds=(end_ms - start_ms) / 1000)
    try:
        if cli_report:
            report_csv, metrics = vtune_cli_hotspots(executable, result_dir, start_ms, end_ms, timeout_seconds)
        else:
            if "Collector Type: User-mode sampling and tracing" not in text:
                raise ValueError("Database export requires user-mode Hotspots sampling; use --vtune-cli-report for other collectors")
            report_csv, metrics = vtune_dicer_hotspots(result_dir / "sqlite-db" / "dicer.db", start_ms, end_ms,
                                                       elapsed_seconds, target_pid, timeout_seconds, **recovery)
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        return unavailable(f"VTune report failed: {error}")
    reader = csv.DictReader(io.StringIO(report_csv.lstrip("\ufeff"), newline=""))
    if not set(VTUNE_HOTSPOT_COLUMNS).issubset(reader.fieldnames or ()):
        return unavailable("VTune report CSV is missing required columns")
    rows = list(reader)
    try:
        if any(None in row or not all(isinstance(row[key], str) for key in VTUNE_HOTSPOT_COLUMNS) for row in rows):
            raise ValueError("malformed CSV row")
        times = [(float(row["CPU Time"]), float(row["CPU Time:Spin Time"] or 0)) for row in rows]
        if not any(cpu > 0 for cpu, _ in times) or any(not math.isfinite(x) or x < 0 for row in times for x in row):
            raise ValueError("invalid or empty CPU times")
    except ValueError as error:
        return unavailable(f"VTune report CSV: {error}")
    try:
        write_report(capture / "vtune-route-hotspots.csv", report_csv)
    except OSError as error:
        return unavailable(f"Could not write VTune report CSV: {error}")
    if recovering:
        result["coverageStatus"] = "covered"
        result["collectorWarning"] = (f"{collector_failure} after the summary was written. "
                                      "Hotspots recovered from the independently validated result database. "
                                      "See vtune-hotspots.stderr.log for collector diagnostics.")
    return dict(result, valid=True, hotspots=rows, **metrics)


def diagnostics(capture, start, end, intervals, component_window="ocean-floor"):
    native_file = capture / "native" / "native-events.csv"
    java_file = capture / "native" / "java-events.csv"
    components_file = capture / "component-timing.csv"
    frames_file = capture / "frame-trace.csv"
    slow_file = capture / "native" / "slow-frames.csv"
    notes_file = capture / "native" / "capture-notes.txt"
    notes = notes_file.read_text(encoding="utf-8") if notes_file.exists() else ""
    cap = re.search(r"\bcapture_limit=(\d+)\b", notes)
    polls = read_csv(slow_file) if slow_file.exists() else []
    stamps = [utc_timestamp(row["wall_time"]) for row in polls]
    steady_polls = [row for row, stamp in zip(polls, stamps) if start <= stamp < end]
    # A poll can include earlier frames and prior scene revisions.
    steady_frames = {(row["sequence"], row["scene_revision"]) for row in steady_polls}
    expected_trace = {index for index, ns in enumerate(intervals, 1) if ns >= FRAME_TRACE_THRESHOLD_NS}
    report = {"nativeEvents": 0, "javaEvents": 0, "nativeEventsTotal": 0, "javaEventsTotal": 0,
              "componentTop": [], "nativeCpuSelfTop": [], "javaStageTop": [], "slowFrameStageTop": [],
              "frameTraceRows": 0, "frameTraceFrames": 0, "frameTracePresent": False,
              "frameTraceExpectedLongFrames": len(expected_trace), "frameTraceMissingLongFrames": sorted(expected_trace),
              "captureLimit": int(cap[1]) if cap else None,
              "capturedFrames": len(polls), "steadyCapturedFrames": len(steady_polls),
              "firstCaptureUtc": min(stamps).isoformat() if stamps else None,
              "lastCaptureUtc": max(stamps).isoformat() if stamps else None,
              "javaLostEventsMax": max((int(row["java_lost_events"]) for row in steady_polls), default=0),
              "nativeLostEventsMax": max((int(row["native_lost_events"]) for row in steady_polls), default=0)}
    report["captureLimitReached"] = bool(cap and len(polls) >= int(cap[1]))
    if components_file.exists():
        rows = [r for r in read_csv(components_file) if r["window"] == component_window]
        valid = all(r["stage"] and int(r["frames"]) == len(intervals) + 1 and int(r["calls"]) >= 0
                    and all(math.isfinite(float(r[key])) and float(r[key]) >= 0 for key in ("total_ms", "ms_per_frame")) for r in rows)
        if valid:
            report["componentTop"] = sorted(rows, key=lambda r: float(r["total_ms"]), reverse=True)[:20]
    if native_file.exists():
        rows = read_csv(native_file)
        report["nativeEventsTotal"] = len(rows)
        rows = [row for row in rows if (row["sequence"], row["scene_revision"]) in steady_frames]
        report["nativeEvents"] = len(rows)
        stages = collections.Counter()
        for row in rows:
            if row.get("thread_cpu_self_ns", "-1") not in ("", "-1"):
                stages[row["stage"]] += int(row["thread_cpu_self_ns"])
        report["nativeCpuSelfTop"] = top(stages)
    if java_file.exists():
        rows = read_csv(java_file)
        report["javaEventsTotal"] = len(rows)
        rows = [row for row in rows if (row["sequence"], row["scene_revision"]) in steady_frames]
        report["javaEvents"] = len(rows)
        stages = collections.Counter()
        for row in rows:
            stages[row["stage"]] += int(row["duration_ns"])
        report["javaStageTop"] = top(stages)
    if frames_file.exists():
        with frames_file.open(encoding="utf-8-sig", newline="") as stream:
            reader = csv.DictReader(stream)
            if not {"window", "frame", "interval_ms", "stage", "nanos"}.issubset(reader.fieldnames or ()):
                raise ValueError(f"Frame trace is missing required columns: {frames_file}")
            rows = [r for r in reader if r["window"] == component_window]
        trace_frames = {int(r["frame"]) for r in rows}
        if not trace_frames.issubset(range(0, len(intervals) + 1)):
            raise ValueError(f"Frame trace has indexes outside the formal timing CSV: {frames_file}")
        for row in rows:
            index = int(row["frame"])
            expected_ns = intervals[index - 1] if index else 0
            if (not math.isclose(float(row["interval_ms"]) * 1e6, expected_ns, rel_tol=0, abs_tol=1)
                    or not row["stage"] or int(row["nanos"]) < 0):
                raise ValueError(f"Frame trace row disagrees with formal timing at frame {index}: {frames_file}")
        report["frameTracePresent"] = True
        report["frameTraceRows"] = len(rows)
        report["frameTraceFrames"] = len(trace_frames - {0})
        report["frameTraceMissingLongFrames"] = sorted(expected_trace - trace_frames)
        slow = {int(r["frame"]) for r in rows if float(r["interval_ms"]) > 25}
        stages = collections.Counter()
        for row in rows:
            if int(row["frame"]) in slow:
                stages[row["stage"]] += int(row["nanos"])
        report["slowFrameStageTop"] = top(stages)
    return report


def fmt(value, digits=3):
    return "—" if value is None else f"{value:.{digits}f}"


def read_evidence(label, load, errors):
    try:
        return load()
    except (OSError, ValueError, RuntimeError, KeyError, TypeError, csv.Error) as error:
        errors.append(f"{label}: {error}")
        return None


def sampling_limits(suite, status, deep, memory):
    if status is not None:
        jfr_limit = status.get("jfrMaxSizeMiB")
        vtune_limit = status.get("vtuneDataLimit")
    else:
        launch_path = suite / "launch.json"
        launch = read_json(launch_path) if launch_path.exists() else {}
        match = re.search(r"\bmaxsize=(0|\d+m)(?:,|$)", next((arg for arg in launch.get("vm", [])
                          if arg.startswith("-XX:StartFlightRecording=")), ""), re.IGNORECASE)
        jfr_limit = int(match[1].lower().removesuffix("m")) if match else None
        vtune_limit = None
    return {"jfrMaxSizeMiB": jfr_limit, "vtuneDataLimit": vtune_limit,
            "nativeSlowFrameLimit": (status or {}).get("nativeSlowFrameLimit", (deep or {}).get("captureLimit")),
            "jobCommitLimitBytes": (memory or {}).get("jobCommitLimitBytes"),
            "commitWarningGB": COMMIT_WARNING_BYTES / 1e9}


FRAME_LATENCY_METRICS = (("P50", "p50Ms", "ms"), ("P95", "p95Ms", "ms"),
                         ("P99", "p99Ms", "ms"), ("Maximum", "maxMs", "ms"),
                         ("Variance", "varianceMs2", "ms²"), ("Standard deviation", "stddevMs", "ms"))


def frame_latency_gate(candidate, baseline):
    rows = []
    for label, key, unit in FRAME_LATENCY_METRICS:
        old, new = baseline[key], candidate[key]
        limit = old * .7
        rows.append(dict(metric=label, unit=unit, baseline=old, candidate=new, limit=limit,
                         reduction=1 - new / old if old > 0 else None, passed=0 <= new <= limit))
    return dict(passed=all(row['passed'] for row in rows), rows=rows)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("suite", type=Path)
    parser.add_argument("--jfr-exe", required=True)
    parser.add_argument("--vtune", required=True)
    parser.add_argument("--vtune-report-timeout-seconds", type=int, default=900)
    parser.add_argument("--vtune-cli-report", action="store_true", help="Explicitly use the slower VTune CLI exporter")
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--require-complete", action="store_true")
    parser.add_argument("--require-steady-deep", action="store_true")
    parser.add_argument("--require-timing-limits", action="store_true", help="Fail unless P95 <= 10 ms and every frame <= 16.67 ms")
    parser.add_argument("--require-frame-latency-reduction", action="store_true",
                        help="Require a complete comparison and at least 30%% lower P50, P95, P99, max, variance and stddev")
    args = parser.parse_args()
    if args.vtune_report_timeout_seconds <= 0:
        parser.error("--vtune-report-timeout-seconds must be positive")
    if args.require_frame_latency_reduction and not args.baseline:
        parser.error("--require-frame-latency-reduction requires --baseline")
    suite = args.suite.resolve()
    if args.baseline and args.baseline.resolve() == suite:
        parser.error("--baseline must be a different capture directory")
    manifest = read_json(suite / "suite.json")
    capture = suite / "performance-capture"
    capture.mkdir(parents=True, exist_ok=True)
    reports = Path(manifest["reports"])
    if not reports.is_absolute():
        reports = (suite / reports).resolve()
    combined = manifest["suite"] == "HiddenCombinedStress"
    timing_name = "combined-stress-rt.csv" if combined else "ocean-floor-2560x1494-timing.csv"
    component_window = "combined-stress" if combined else "ocean-floor"
    marker = "COMBINED_STRESS_TIMING_WINDOW" if combined else "WATER_SWEEP_TIMING_WINDOW"
    errors = []
    stress_fixture = (read_evidence("Stress fixture", lambda: read_json(suite / "combined-stress-fixture.json"), errors)
                      if combined else None)
    route = (stress_fixture or {}).get("route") if combined else "ocean-floor"
    timing_path = reports / timing_name
    intervals = read_evidence("Frame timing", lambda: frame_intervals(timing_path, combined), errors)
    frame_rows = read_csv(timing_path) if intervals and combined else None
    frame = frame_metrics(intervals) if intervals else None
    travel = (read_evidence("Stress route", lambda: read_json(reports / "combined-stress-rt.json"), errors)
              if combined else None)
    memory = read_evidence("Process and memory", lambda: memory_metrics(suite), errors)
    policy_path = suite / "reference-policy.json"
    policy = (read_evidence("Reference policy", lambda: read_json(policy_path), errors) or {}) if policy_path.exists() else {}
    window = read_evidence("Formal timing window", lambda: route_window(suite / "client.log", marker), errors)
    status_path = capture / "capture-status.json"
    status = read_evidence("Collector status", lambda: read_json(status_path), errors) if status_path.exists() else None
    jfr_path = capture / "steady.jfr"
    if not jfr_path.exists():
        jfr_path = suite / "steady.jfr"
    jfr = deep = None
    vtune = {"valid": False, "reason": "Formal timing window unavailable"}
    if window:
        begin, finish = window
        if jfr_path.is_file() and jfr_path.stat().st_size > 0:
            jfr = read_evidence("JFR", lambda: jfr_metrics(jfr_path, args.jfr_exe, capture, begin, finish, frame_rows, intervals), errors)
        else:
            errors.append(f"Missing or empty JFR: {jfr_path}")
        if frame:
            deep = read_evidence("Internal timing", lambda: diagnostics(capture, begin, finish, intervals, component_window), errors)
        vtune = vtune_window(capture, args.vtune, begin, finish,
                             timeout_seconds=args.vtune_report_timeout_seconds, capture_status=status,
                             cli_report=args.vtune_cli_report)
    if jfr and jfr['cpuFrameDiagnostics']['available']:
        cpu_diagnostics = jfr['cpuFrameDiagnostics']
        gpu_path = next((p for p in (capture / 'gpu-stages.csv', suite / 'gpu-stages.csv') if p.is_file()), None)
        scopes = {}
        if gpu_path:
            try:
                scopes = native_gpu_by_sequence(gpu_path)
            except (OSError, KeyError, ValueError, csv.Error):
                cpu_diagnostics['nativeGpuNote'] = 'Native GPU scopes CSV could not be parsed'
        else:
            cpu_diagnostics['nativeGpuNote'] = 'Native GPU scopes CSV unavailable'
        for row in cpu_diagnostics['tail']:
            if row['matches'] == 1:
                row['nativeGpuScopes'] = scopes.get(row['sequence'], [])
                row['previousNativeGpuScopes'] = scopes.get(row['previousSequence'], [])
    if status:
        if status.get("runnerExitCode") != 0 or status.get("runnerTimedOut"):
            errors.append(f"Acceptance runner exit={status.get('runnerExitCode')}, timed out={status.get('runnerTimedOut')}")
        errors.extend(status.get("errors", []))
    if memory and (memory["exitCode"] != 0 or memory["timedOut"] or memory["processStatus"] != "completed"):
        errors.append(f"Client status={memory['processStatus']}, exit={memory['exitCode']}, timed out={memory['timedOut']}")
    if not vtune["valid"]:
        errors.append(f"VTune: {vtune['reason']}")
    check = {
        "formal frame intervals": frame and frame["frames"] == (travel["frames"] if travel else EXPECTED_INTERVALS),
        "JFR CPU samples": jfr and jfr["eventCounts"].get("jdk.ExecutionSample", 0),
        "JFR allocation samples": jfr and jfr["eventCounts"].get("jdk.ObjectAllocationSample", 0),
        "JFR samples spanning both window boundaries": jfr and jfr["samplesBracketWindow"],
        "captured native deep events": deep and deep["nativeEventsTotal"],
        "captured Java deep events": deep and deep["javaEventsTotal"],
        "formal-window component timing": deep and deep["componentTop"],
        "formal-window long-frame trace": deep and deep["frameTracePresent"] and not deep["frameTraceMissingLongFrames"],
    }
    if combined:
        if travel and travel.get('route') == 'new-world-stationary-sample':
            check['fixed camera for the full 600-tick sample'] = (
                route == 'new-world-combined-stress' and travel.get('valid') is True
                and travel['ticks'] == 600 and travel['blocksPerTick'] == 0 and frame_rows
                and all(tuple(float(row[k]) for k in ('x', 'y', 'z', 'yaw', 'pitch')) ==
                        (329.231, 94.36814, 186.926, 125.4, 9.1) for row in frame_rows))
        else:
            check["valid 600-tick stress route at 2 blocks per tick"] = (
                route in ("new-world-combined-stress", "1122-combined-stress")
                and travel and travel.get("valid") is True and travel["route"] == route
                and travel["ticks"] == 600 and travel["blocksPerTick"] == 2)
        if (status or {}).get("cpuFrameTimeline") is True:
            check["CPU timeline joined to formal frame intervals"] = jfr and jfr['cpuFrameDiagnostics'].get('matchedFrames', 0) > 0
        if route == "new-world-combined-stress":
            check["new-world stress start position"] = travel and all(
                abs(travel[key] - value) < .1
                for key, value in zip(("startX", "startY", "startZ"), (329.231, 94.36814, 186.926)))
        if travel and travel.get('route') == 'new-world-stationary-sample':
            route = travel['route']
    has_steady_deep = bool(deep and deep["nativeEvents"] and deep["javaEvents"]
                           and not deep["nativeLostEventsMax"] and not deep["javaLostEventsMax"])
    window_only = (status or {}).get("nativeSlowFrameWindowOnly") is True
    if args.require_steady_deep or window_only:
        check["loss-free Java and native deep events within the formal window"] = has_steady_deep
    if window_only:
        check["all deep captures inside the formal window"] = deep and deep["steadyCapturedFrames"] == deep["capturedFrames"]
    errors.extend(f"Missing or incomplete {name}" for name, valid in check.items() if not valid)
    limits = sampling_limits(suite, status, deep, memory)
    result = {
        "suite": str(suite), "route": route, "effectWater": True,
        "resolution": f"{manifest['width']}x{manifest['height']}", "frames": frame,
        "memory": memory, "referencePolicy": policy, "jfr": jfr,
        "deepDiagnostics": deep, "vtune": vtune, "captureStatus": status,
        "complete": not errors, "issues": errors, "steadyDeepComplete": has_steady_deep,
        "steadyDeepRequired": args.require_steady_deep or window_only, "samplingLimits": limits,
    }
    if combined:
        result["travel"] = travel
    baseline = None
    latency_gate = None
    if args.baseline:
        other = args.baseline.resolve()
        bm = read_json(other / "suite.json")
        br = Path(bm["reports"])
        if not br.is_absolute():
            br = (other / br).resolve()
        baseline_frame = frame_metrics(frame_intervals(br / timing_name, combined))
        baseline_memory = memory_metrics(other)
        if combined:
            bt = read_json(br / "combined-stress-rt.json")
            route_fields = ("route", "seed", "ticks", "blocksPerTick", "startX", "startY", "startZ", "width", "height", "renderDistance")
            same_route = (travel and bt.get("valid") is True and baseline_frame["frames"] == bt["frames"]
                          and all(bt[key] == travel[key] for key in route_fields)
                          and read_json(other / "combined-stress-fixture.json")["levelDatSha256"]
                          == read_json(suite / "combined-stress-fixture.json")["levelDatSha256"])
        else:
            same_route = baseline_frame["frames"] == EXPECTED_INTERVALS
        if (bm["suite"] != manifest["suite"] or not same_route or baseline_memory["exitCode"] != 0
                or baseline_memory["timedOut"] or baseline_memory["processStatus"] != "completed"):
            errors.append(f"Baseline did not complete successfully: {other}")
        else:
            baseline = {"frame": baseline_frame, "memory": baseline_memory, "suite": str(other)}
            result["baseline"] = baseline
        if args.require_frame_latency_reduction:
            old_report = read_evidence("Baseline performance report", lambda: read_json(
                other / "performance-capture/performance-summary.json"), errors)
            if not (old_report and old_report.get("complete") is True and old_report.get("steadyDeepComplete") is True
                    and old_report.get("frames") == baseline_frame and has_steady_deep):
                errors.append("Frame latency gate requires complete, loss-free deep capture for both runs")
            if not all(p and p.get("latencyAndFpsReferenceEligible") is True
                       for p in (policy, (old_report or {}).get("referencePolicy"))):
                errors.append("Frame latency gate requires both runs to qualify as GPU latency references")
            if any(bm.get(key) != manifest.get(key) for key in ("width", "height", "renderDistance", "shadowScale")):
                errors.append("Frame latency gate requires the same resolution, render distance and shadow scale")
            if not errors and baseline is not None and frame is not None:
                latency_gate = frame_latency_gate(frame, baseline_frame)
                result["frameLatencyGate"] = latency_gate
    result["complete"] = not errors
    write_report(capture / "performance-summary.json", json.dumps(redact(result), indent=2) + "\n")

    lines = ["# Effect-water performance report", "",
             f"- Capture complete: **{result['complete']}**.",
             f"- Candidate: `{suite.name}`; route: {result['route']}; resolution: {result['resolution']}; frames: {(frame or {}).get('frames', 'unavailable')}.",
             f"- GPU reference: {policy.get('mode', 'unknown')}; eligible: {policy.get('latencyAndFpsReferenceEligible', False)}.",
             f"- Capture limits: JFR {limits['jfrMaxSizeMiB']} MiB (retention; 0 = unlimited), VTune data-limit={limits['vtuneDataLimit']}, "
             f"native deep {limits['nativeSlowFrameLimit']} frames, process-tree memory limit {limits['jobCommitLimitBytes']} bytes (0 = unlimited).",
             f"- Process-tree commit exceeded {limits['commitWarningGB']:g} GB: {(memory or {}).get('commitExceeded10GB', 'unavailable')} (reported only)."]
    if vtune.get("collectorWarning"):
        lines.append(f"- {vtune['collectorWarning']}")
    if errors:
        lines.extend(["", "## Capture issues", "", *(f"- {error}" for error in errors)])
    if not all(section is not None for section in (frame, memory, jfr, deep)):
        report = capture / "performance-summary.md"
        lines.extend(["", "Available sections are preserved in `performance-summary.json`."])
        write_report(report, "\n".join(lines) + "\n")
        print(f"PERF_REPORT: {report}")
        if args.require_complete or args.require_steady_deep or args.require_frame_latency_reduction:
            raise SystemExit("Incomplete capture: " + "; ".join(errors))
        return
    lines.extend(["", "## FPS and memory", "", "| Metric | Candidate | Previous candidate | Change |", "|---|---:|---:|---:|"])
    metrics = [("Average FPS", "averageFps", "fps", 3), ("1% low FPS", "onePercentLowFps", "fps", 3),
               ("Mean frame time", "meanMs", "ms", 3),
               ("Frame standard deviation", "stddevMs", "ms", 3), ("Frame variance", "varianceMs2", "ms²", 3),
               ("P50", "p50Ms", "ms", 3), ("P95", "p95Ms", "ms", 3), ("P99", "p99Ms", "ms", 3),
               ("Maximum frame", "maxMs", "ms", 3), ("Frames over 10 ms", "over10ms", "frames", 0),
               ("Frames over 16.67 ms", "over16_67ms", "frames", 0), ("Over-budget time", "overBudgetMs", "ms", 3),
               ("Frames over 25 ms", "over25ms", "frames", 0),
               ("Longest >25 ms run", "longestOver25ms", "frames", 0)]
    for label, key, unit, digits in metrics:
        current = frame[key]
        old = baseline["frame"].get(key) if baseline else None
        change = "—" if old is None else f"{current-old:+.{digits}f} {unit}"
        lines.append(f"| {label} | {fmt(current,digits)} {unit} | {fmt(old,digits) if old is not None else '—'}" + (f" {unit}" if old is not None else "") + f" | {change} |")
    for label, key, unit, digits in [("Peak process-tree commit", "peakCommitGB", "GB", 3),
                                     ("Peak private bytes", "peakPrivateGiB", "GiB", 3),
                                     ("Peak working set", "peakWorkingSetGiB", "GiB", 3)]:
        current = memory[key]; old = baseline["memory"].get(key) if baseline else None
        change = "—" if old is None else f"{current-old:+.{digits}f} {unit}"
        lines.append(f"| {label} | {fmt(current,digits)} {unit} | {fmt(old,digits) if old is not None else '—'}" + (f" {unit}" if old is not None else "") + f" | {change} |")
    if baseline:
        lines.extend(["", "Raw comparison only: verify both `levelDatSha256`, pre-run GPU load, and resident water-mesh counts before attributing changes to code."])
    if latency_gate is not None:
        lines.extend(["", "## Whole-frame latency gate (each metric −30%)", "",
                      "This numeric gate does not certify same-frame image quality.", "",
                      "| Metric | Baseline | Candidate | Limit | Reduction | Result |", "|---|---:|---:|---:|---:|---|"])
        for row in latency_gate["rows"]:
            unit = row["unit"]
            reduction = "—" if row["reduction"] is None else f"{row['reduction']:.2%}"
            status = "PASS" if row["passed"] else "FAIL"
            lines.append(f"| {row['metric']} | {row['baseline']:.6f} {unit} | {row['candidate']:.6f} {unit} | "
                         f"{row['limit']:.6f} {unit} | {reduction} | {status} |")
    if jfr["lightingPresentedFrames"]:
        lines.extend(["", "## Current-frame handoff", "",
                      f"Timestamp coverage across {jfr['lightingPresentedFrames']:,} presented frames in the JFR window.", "",
                      "| JFR field | Field present | Nonzero timestamp |", "|---|---:|---:|"])
        for name, coverage in jfr["lightingTimestampFrames"].items():
            lines.append(f"| `{name}` | {coverage['present']} | {coverage['nonzero']} |")
        lines.extend(["", "Render wait measures the early output wait. Display commit wait measures the remaining wait before swap. "
                      "Their union counts shared time once and uses only the early wait on the synchronous path and in legacy recordings. "
                      "Post-offer submit outside waits measures how much native submit continued after output was offered while the render thread was outside both waits.", "",
                      "| Interval | Measured frames | Mean (ms) | P95 (ms) |", "|---|---:|---:|---:|"])
        for name, item in jfr["framePathMs"].items():
            lines.append(f"| {name} | {item['frames']} | {item['mean']:.3f} | {item['p95']:.3f} |")
    cpu_diagnostics = jfr["cpuFrameDiagnostics"]
    lines.extend(["", "## CPU timeline of the slowest formal frames", ""])
    if not cpu_diagnostics["available"]:
        lines.append(cpu_diagnostics["reason"] + ".")
    else:
        lines.extend([f"Matched {cpu_diagnostics['matchedFrames']:,} of {cpu_diagnostics['frames']:,} intervals; "
                      f"{cpu_diagnostics['ambiguousFrames']:,} ambiguous intervals and "
                      f"{cpu_diagnostics['unmatchedSamples']:,} unmatched CPU events.", "",
                      "Times below are in ms. Fence is inside submit and swap is inside present; don't add nested intervals. "
                      "GL GPU timings come from separately collected queries; an em dash means no paired measurement.", "",
                      "| Frame | Interval | RT seq (prev) | Before frame | Extract | Render | Submit / fence | Present / swap | Limiter | After frame | GL GPU (prev) |",
                      "|---:|---:|---|---:|---:|---:|---|---|---:|---:|---|"])
        def ms(value):
            return "—" if value is None else f"{value:.3f}"
        for row in cpu_diagnostics["tail"]:
            if row["matches"] != 1:
                lines.append(f"| {row['frame']} | {ms(row['intervalMs'])} | No unique CPU record ({row['matches']} matches) |" + " — |" * 8)
                continue
            phases = row["phasesMs"]
            seq = f"{row['sequence'] or '—'} ({row['previousSequence'] or '—'})"
            lines.append(f"| {row['frame']} | {ms(row['intervalMs'])} | {seq} | {ms(row['beforeRenderFrameMs'])} | "
                         f"{ms(phases.get('extract'))} | {ms(phases.get('render'))} | "
                         f"{ms(phases.get('submit'))} / {ms(phases.get('fence'))} | {ms(phases.get('present'))} / {ms(phases.get('swap'))} | "
                         f"{ms(phases.get('limit'))} | {ms(row['afterRenderFrameMs'])} | {ms(row['glGpuMs'])} ({ms(row['previousGlGpuMs'])}) |")
        coverage = ", ".join(f"{phase} {count:,}" for phase, count in cpu_diagnostics["coverage"].items())
        incomplete = ", ".join(f"{phase} {count:,}" for phase, count in cpu_diagnostics["incomplete"].items()) or "none"
        lines.extend(["", f"Paired timestamps by phase: {coverage}. Partial or invalid pairs: {incomplete}.", "",
                      "Additional subintervals and upload calls (offsets relative to CPU render frame start):", ""])
        if note := cpu_diagnostics.get('nativeGpuNote'):
            lines.append(note + ".")
        lines.append("Native GPU scopes are elapsed timings and can overlap or nest. They cannot be added or put directly on the GL clock.")
        for row in cpu_diagnostics["tail"]:
            if row["matches"] != 1:
                continue
            phases, light = row["phasesMs"], row["lightingMs"]
            ops = ", ".join(f"{op['operation']}[{op['slot']}], +{ms(op['offsetMs'])} ms, {ms(op['ms'])} ms"
                            + (" (failed)" if not op['success'] else "") for op in row["dryUploads"]) or "—"
            lines.append(f"- Frame {row['frame']}: configure {ms(phases.get('configure'))} ms, acquire {ms(phases.get('acquire'))} ms, "
                         f"blit {ms(phases.get('blit'))} ms; RT output wait {ms(light.get('Render wait'))} ms, "
                         f"display commit wait {ms(light.get('Display commit wait'))} ms; dry-surface upload: {ops}.")
            def scope_list(key):
                return ", ".join(f"{s['name']} ({s['queue']}) {ms(s['ms'])} ms" for s in row[key]) or "—"
            lines.append(f"  GL GPU ready gap {ms(row['glGpuReadyMs'])} ms, previous {ms(row['previousGlGpuReadyMs'])} ms; "
                         f"previous GL after submit {ms(row['previousGlGpuAfterSubmitMs'])} ms. "
                         f"Native GPU scopes: {scope_list('nativeGpuScopes')}. Previous: {scope_list('previousNativeGpuScopes')}.")
    lines.extend(["", "## JFR steady-window ranking", "", f"Window: {jfr['windowSeconds']:.2f}s; samples: CPU {jfr['eventCounts'].get('jdk.ExecutionSample',0)}, native {jfr['eventCounts'].get('jdk.NativeMethodSample',0)}, allocation {jfr['eventCounts'].get('jdk.ObjectAllocationSample',0)}; GC pause {jfr['gcPauseSeconds']:.4f}s.", "",
                  f"Stack export depth: {jfr['exportStackDepth']}; recording size: {jfr['recordingBytes']:,} bytes. File size alone cannot determine whether retention rolled over.", "",
                  "| Rank | CPU method (samples) | Allocation site (sampled bytes) | Park site (seconds) | Monitor site (seconds) |", "|---:|---|---|---|---|"])
    for index in range(15):
        cells = []
        for key, precision in [("cpuSamplesTop", 0), ("allocationBytesTop", 0), ("threadParkSecondsTop", 4), ("monitorWaitSecondsTop", 4)]:
            item = jfr[key][index] if index < len(jfr[key]) else None
            cells.append(f"{item['site']} ({item['value']:.{precision}f})" if item else "—")
        lines.append(f"| {index+1} | " + " | ".join(cells) + " |")
    lines.extend(["", "CPU sample call sites (leaf method followed by its caller):", "", "| Rank | Method <- caller | Samples |", "|---:|---|---:|"])
    for i, item in enumerate(jfr["cpuCallersTop"][:20], 1):
        lines.append(f"| {i} | {item['site']} | {item['value']} |")
    lines.extend(["", "Source lines for the five highest-ranked CPU methods (exclusive execution samples):", "",
                  "| Method | Source line | Samples |", "|---|---:|---:|"])
    for site, source_lines in jfr["cpuSourceLinesBySite"].items():
        for row in source_lines:
            lines.append(f"| {site} | {row['site']} | {row['value']} |")
    lines.extend(["", f"Estimated allocation rate from JFR sample weights: "
                  f"{jfr['sampledAllocationWeightBytes'] / jfr['windowSeconds'] / 1e6:.2f} MB/s."])
    for title, key in [("CPU samples", "cpuStacksBySite"), ("Sampled allocation bytes", "allocationStacksBySite")]:
        for site, stacks in jfr[key].items():
            lines.extend(["", f"{title}: `{site}`", "", "| Stack (leaf to caller) | Value |", "|---|---:|"])
            for item in stacks:
                lines.append(f"| {item['site']} | {item['value']:,} |")
    lines.extend(["", "## Deep internal timing", "",
                  f"Formal frame trace covers {deep['frameTraceFrames']:,} intervals with {len(deep['frameTraceMissingLongFrames']):,} missing of {deep['frameTraceExpectedLongFrames']:,} expected ≥16.667 ms intervals. Deep capture covers {deep['steadyCapturedFrames']:,} of {deep['capturedFrames']:,} captured frames within the formal window. Capture limit reached: {deep['captureLimitReached']}.",
                  f"Deep rows in window / total: Java {deep['javaEvents']:,} / {deep['javaEventsTotal']:,}, native {deep['nativeEvents']:,} / {deep['nativeEventsTotal']:,}. Maximum reported lost events in window: Java {deep['javaLostEventsMax']:,}, native {deep['nativeLostEventsMax']:,}.", "",
                  "Top component times (sum across the formal frame window):", "", "| Rank | Component | Total ms | Calls | ms/frame |", "|---:|---|---:|---:|---:|"])
    for i, row in enumerate(deep["componentTop"][:20], 1):
        lines.append(f"| {i} | {row.get('stage','?')} | {float(row.get('total_ms',0)):.3f} | {row.get('calls','')} | {float(row.get('ms_per_frame',0)):.6f} |")
    for title, key, divisor, unit in [("Native deep trace CPU self time", "nativeCpuSelfTop", 1e6, "ms"), ("Java diagnostic stage duration", "javaStageTop", 1e6, "ms"), ("Stage time in frames over 25 ms", "slowFrameStageTop", 1e6, "ms")]:
        lines.extend(["", f"{title} ({deep['nativeEvents'] if key=='nativeCpuSelfTop' else deep['javaEvents'] if key=='javaStageTop' else frame['over25ms']} source rows):", "", "| Rank | Stage | Total |", "|---:|---|---:|"])
        for i, item in enumerate(deep[key][:15], 1):
            lines.append(f"| {i} | {item['site']} | {item['value']/divisor:.3f} {unit} |")
    lines.extend(["", "## VTune window check", "",
                  f"Collector status: {vtune.get('collectorStatus') or 'not recorded'}, exit: {vtune.get('collectorExitCode')}. "
                  f"Coverage: **{vtune.get('coverageStatus', 'unavailable')}**, overlap: {vtune.get('windowCoverageSeconds',0):.3f}s. "
                  f"Valid hotspots: **{vtune.get('valid',False)}**."])
    if vtune.get("startUtc"):
        lines.append(f"Formal UTC window: {vtune['formalStartUtc']} to {vtune['formalEndUtc']}. Collected UTC window: {vtune['startUtc']} to {vtune['stopUtc']}.")
    if vtune.get("attachRequestedUtc"):
        lines.append(f"Attach requested at {vtune['attachRequestedUtc']} ({vtune['attachTrigger']}).")
    if vtune.get("reason"):
        lines.append(vtune["reason"])
    if vtune.get("valid"):
        lines.append(f"Export: `{vtune['reportMethod']}`. Steady slice {vtune['reportStartOffsetSeconds']:.3f}s to "
                     f"{vtune['reportEndOffsetSeconds']:.3f}s from collection start "
                     f"({vtune['reportWindowSeconds']:.3f}s, {vtune['clockGuardSeconds']}s UTC guard per edge).")
        if "sampleCount" in vtune:
            lines.append(f"CPU samples: {vtune['sampleCount']:,}. Total sampled CPU time: {vtune['totalCpuSeconds']:.3f}s.")
        lines.extend(["", "| Function | Module | CPU time (s) | Spin time (s) |", "|---|---|---:|---:|"])
        for row in vtune["hotspots"]:
            lines.append(f"| {row['Function']} | {row['Module']} | {row['CPU Time']} | {row['CPU Time:Spin Time']} |")
    else:
        lines.append("VTune data is excluded from root-cause ranking because no validated steady-slice export is available.")
    report = capture / "performance-summary.md"
    write_report(report, "\n".join(lines) + "\n")
    print(f"PERF_REPORT: {report}")
    print(f"FPS={frame['averageFps']:.3f}; P95={frame['p95Ms']:.3f} ms; variance={frame['varianceMs2']:.3f} ms^2; process-tree commit={memory['peakCommitGB']:.3f} GB")
    if jfr["eventCounts"].get("jdk.ExecutionSample", 0):
        first = jfr["cpuSamplesTop"][0]
        print(f"JFR_CPU_RANK_1: {first['site']} ({first['value']} samples)")
    if (args.require_complete or args.require_steady_deep or args.require_frame_latency_reduction) and errors:
        raise SystemExit("Incomplete capture: " + "; ".join(errors))
    if args.require_frame_latency_reduction and not (latency_gate and latency_gate["passed"]):
        failed = ", ".join(row["metric"] for row in (latency_gate or {}).get("rows", []) if not row["passed"])
        raise SystemExit("Whole-frame latency gate failed: " + (failed or "comparison unavailable"))
    if args.require_timing_limits and not frame["passesTimingLimits"]:
        raise SystemExit(f"Frame timing gate failed: P95={frame['p95Ms']:.6f} ms, max={frame['maxMs']:.6f} ms, over16.67={frame['over16_67ms']}")


if __name__ == "__main__":
    main()
