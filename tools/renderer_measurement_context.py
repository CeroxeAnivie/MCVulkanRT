"""Keep intrusive memory snapshots separate from clean performance evidence."""
from datetime import datetime
import json


def memory_snapshot_interference(directory, start_ns=None, end_ns=None):
    captures = []
    intervals = []
    for path in sorted(directory.glob("memory-capture-*.json")):
        data = json.loads(path.read_text(encoding="utf-8-sig"))
        start = data.get("startedUtc")
        end = data.get("finishedUtc")
        if not start or not end:
            captures.append(dict(file=path.name, timing_unknown=True))
            continue
        begin = int(datetime.fromisoformat(start.replace("Z", "+00:00")).timestamp() * 1e9)
        finish = int(datetime.fromisoformat(end.replace("Z", "+00:00")).timestamp() * 1e9)
        if start_ns is not None and end_ns is not None:
            begin, finish = max(begin, start_ns), min(finish, end_ns)
            if finish <= begin:
                continue
        captures.append(dict(file=path.name, started_utc=start, finished_utc=end,
                             overlap_ns=finish - begin))
        intervals.append((begin, finish))
    union_ns = 0
    last_end = None
    for begin, finish in sorted(intervals):
        union_ns += max(0, finish - max(begin, last_end if last_end is not None else begin))
        last_end = max(finish, last_end if last_end is not None else finish)
    return dict(interference_detected=bool(captures), captures=captures,
                overlap_ns=union_ns, measured_frames_removed=0,
                caveat="VMMap/jcmd snapshots can perturb execution. Preserve all measured frames; do not claim clean FPS gains from an overlapping window.")
