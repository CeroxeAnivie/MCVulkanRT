"""Read existing 7.1.3 CSVs; never launch a client or modify source recordings."""
import collections
import csv
import hashlib
import json
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RECORDING = ROOT / "run-client/clientGameTest/diagnostics/render-cost/20261104-145350"
DESTINATION = Path(__file__).with_name("followup-analysis.json")


def rows(name):
    segments = sorted(RECORDING.glob(name + ".*"), key=lambda p: int(p.suffix[1:]), reverse=True)
    segments.append(RECORDING / name)
    result = []
    for path in segments:
        if not path.exists():
            continue
        with path.open(encoding="utf-8-sig", newline="") as stream:
            for row in csv.DictReader(stream):
                if None in row or any(value is None for value in row.values()):
                    raise ValueError(f"Incomplete CSV: {path}")
                result.append(row)
    return result


def stats(values):
    values = sorted(values)
    if not values:
        return {"samples": 0}
    return {
        "samples": len(values),
        "total_ms": sum(values),
        **{f"p{p}_ms": values[math.ceil(len(values) * p / 100) - 1] for p in (50, 95, 99)},
        "max_ms": values[-1],
        **{f"over_{limit}_ms": sum(value > limit for value in values) for limit in (5.56, 16.7, 50, 100, 1000)},
    }


def unique(records, keys):
    return list({tuple(row[key] for key in keys): row for row in records}.values())


gpu = unique(rows("rtxpt-native-gpu.csv"), ("session", "queue", "event", "sequence", "begin_tick", "end_tick"))
cpu = unique([row for row in rows("rtxpt-native-cpu.csv") if row["source"] != "incomplete"], ("session", "scope_id"))
submits = unique(rows("rtxpt-submits.csv"), ("session", "sequence", "scope_id"))
resources = rows("rtxpt-resources.csv")
lighting = rows("rtxpt-lighting.csv")
report = {
    "recording": str(RECORDING.relative_to(ROOT)),
    "scope": "Existing DEEP recording only. Session summaries include warmup; session 2 is incomplete motion.",
    "gpu_semantics": "Per-frame matched graphics timestamps are elapsed GPU queue intervals, not isolated shader busy time. Median sums are never used.",
    "cpu_semantics": "Complete distinct scopes only; admission retirement outside SUBMIT is reported separately. Missing/overwritten records are not zero.",
    "sessions": {},
}
for session in sorted({row["session"] for row in submits}, key=int):
    valid = [row for row in submits if row["session"] == session and int(row["sequence"]) > 1
             and all(row[name] == "false" for name in ("failed", "cancelled", "truncated"))]
    grouped = collections.defaultdict(list)
    for row in gpu:
        if row["session"] == session and int(row["sequence"]) > 6:
            grouped[(row["sequence"], row["native_frame"], row["queue"])].append(row)
    combined, spans = [], []
    for frame in grouped.values():
        dispatch = [row for row in frame if row["name"] == "NativeLightingDispatch"]
        rr = [row for row in frame if row["name"] == "NativeDiffuseGiDLSSRR"]
        if len(dispatch) != 1 or len(rr) != 1:
            continue
        a, b = dispatch[0], rr[0]
        if a["frequency"] != b["frequency"] or int(b["begin_tick"]) < int(a["end_tick"]):
            raise ValueError("GPU pair frequency/order mismatch")
        combined.append(float(a["inclusive_ms"]) + float(b["inclusive_ms"]))
        spans.append((int(b["end_tick"]) - int(a["begin_tick"])) * 1000 / int(a["frequency"]))
    scopes = [row for row in cpu if row["session"] == session and not int(row["flags"]) & (2 | 256 | 512 | 1024)]
    by_id = {row["scope_id"]: row for row in scopes}

    def submit_ancestor(row):
        seen = set()
        while True:
            if row["stage"] == "SUBMIT":
                return True
            key = row["parent_scope_id"]
            if key in seen or key not in by_id:
                return False
            seen.add(key)
            row = by_id[key]

    # The current source calls PollResourceRetirement from resourcesCanUpdate
    # before creating the SUBMIT scope. A root retirement scope is therefore
    # reported separately, without attributing it to a later frame sequence.
    preflight = [row for row in scopes if row["stage"] == "RESOURCE_RETIREMENT"
                 and row["parent_scope_id"] == "0" and not submit_ancestor(row)]
    current_resources = [row for row in resources if row["session"] == session]
    first, last = current_resources[0], current_resources[-1]
    current_lighting = [row for row in lighting if row["session"] == session]
    totals = ("built_blases_total", "tlas_generations_total", "exported_mesh_variants_total",
              "geometry_upload_bytes_total", "texture_upload_bytes_total", "attribute_table_visits_total",
              "attribute_migration_bytes_total", "attribute_clears_total", "device_drains_total")
    report["sessions"][session] = {
        "accepted_submit_ms_after_initial": stats([int(row["inclusive_ns"]) / 1e6 for row in valid]),
        "update_submit_ms_after_initial": stats([int(row["inclusive_ns"]) / 1e6 for row in valid if row["kind"] == "UPDATE"]),
        "paired_dispatch_plus_rr_ms": stats(combined),
        "paired_dispatch_to_rr_end_span_ms": stats(spans),
        "preflight_retirement_root_wall_ms": stats([int(row["wall_inclusive_ns"]) / 1e6 for row in preflight]),
        "preflight_scope_note": "Whole session, including warmup; inherited sequence can describe the preceding submit. Both trySubmit and submit call resourcesCanUpdate before diagnosticSubmitBegin.",
        "resource_counter_deltas": {name: {"first": int(first[name]), "last": int(last[name]),
                                             "delta": int(last[name]) - int(first[name])} for name in totals},
        "sparse_source_first_last": [int(row["sources"]) for row in (current_lighting[0], current_lighting[-1])],
        "analytic_represented_lights_first_last": [int(row["represented_lights"]) for row in (first, last)],
    }
frames = rows("frames.csv")
stages = rows("cpu-stages.csv")
longest = max((row for row in frames if row["route_mode"] == "ACTIVE"), key=lambda row: int(row["wall_ns"]))
report["longest_active_frame"] = {
    "row": longest,
    "wall_ms": int(longest["wall_ns"]) / 1e6,
    "thread_cpu_ms": int(longest["thread_cpu_ns"]) / 1e6,
    "thread_cpu_fraction": int(longest["thread_cpu_ns"]) / int(longest["wall_ns"]),
    "stages": [row for row in stages if row["frame"] == longest["frame"]],
    "meaning": "Frame-wide thread CPU, not a measured native GL sub-scope. JFR independently places most terminal samples in the GL draw.",
}
report["limitations"] = [
    "Formal 8-second FPS is taken from BENCHMARK_RESULT, never inferred from these session aggregates.",
    "The existing host diagnostic report records 3765 dropped rows; original JFR and CSV are complementary evidence.",
    "This recording has no native driver stacks or correlated external-fence completion trace for the 49-second GL draw stall.",
    "GPU resolve after RR scope, resource commands, sharing copies and host GL work are outside the paired scope sum.",
    "represented_lights describes the analytic light list; it does not count sparse_sources.",
]
report["inputs_sha256"] = {path.name: hashlib.file_digest(path.open("rb"), "sha256").hexdigest()
                           for path in sorted(RECORDING.iterdir()) if path.is_file() and path.suffix in (".csv", ".json", ".md")}
DESTINATION.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
for session, value in report["sessions"].items():
    print(json.dumps({"session": session, **{key: value[key] for key in (
        "paired_dispatch_plus_rr_ms", "paired_dispatch_to_rr_end_span_ms", "preflight_retirement_root_wall_ms",
        "sparse_source_first_last", "analytic_represented_lights_first_last")}}, ensure_ascii=False))
