"""Attribute sampled native submissions to same-frame owner-thread call sites."""

import argparse
import csv
import json
from collections import Counter, defaultdict
from pathlib import Path
from statistics import mean


def callsite_id(label):
    value = 14695981039346656037
    for byte in label.encode():
        value = ((value ^ byte) * 1099511628211) & 0xffffffffffffffff
    return f"{value:x}"


LABELS = {callsite_id(s): s for s in (
    "owner-before-animation owner-animation owner-acquire-backbuffer owner-render-passes "
    "owner-capture-window-output owner-post-render-callback owner-present native-render "
    "native-pre-render native-frame-command-open native-frame-scene-refresh native-scene-cache-open "
    "native-skinned-blas-update native-mesh-read-transitions native-sample-render-code native-frame-submit "
    "native-close-commands native-execute-commands native-record-shared-output native-signal-ready "
    "native-post-update native-post-render resource-retirement-poll "
    "native-geometry-block-placement native-pose-group-promotion").split()}


def rows(path):
    with path.open(encoding="utf-8-sig", newline="") as source:
        yield from csv.DictReader(source)


def covered_time(interval, spans):
    start, stop = interval
    total, cursor = 0, start
    for begin, end in sorted(spans):
        begin, end = max(begin, cursor), min(end, stop)
        if end > begin:
            total += end - begin
            cursor = end
    return total


def partition(events, owner):
    start, stop, owner_thread = owner
    edges = {start, stop}
    spans = []
    inclusive = Counter()
    for row in events:
        if int(row['thread_id']) != owner_thread:
            continue
        label = LABELS.get(row['subject_hex'], row['stage'])
        # Summary, synthesized row counters and diagnostic lock overlays are
        # independent observations of time already measured on this thread.
        if label == 'FrameOwnerExecute' or label.startswith('DiagnosticMutex') or int(row['flags']) & 4096:
            continue
        begin = int(row['begin_ns'])
        end = min(stop, begin + int(row['inclusive_ns']))
        begin = max(start, begin)
        if end <= begin:
            continue
        inclusive[label] += end - begin
        spans.append((begin, end, label))
        edges.update((begin, end))
    exclusive = Counter()
    ordered = sorted(edges)
    for begin, end in zip(ordered, ordered[1:]):
        choices = [(b-a, label.startswith('owner-'), label) for a,b,label in spans if a<=begin and end<=b]
        label = min(choices)[-1] if choices else 'unattributed owner time'
        exclusive[label] += end - begin
    return inclusive, exclusive


def report(replay, long_ms):
    folder = replay / 'performance-capture' / 'native'
    events = defaultdict(list)
    for row in rows(folder / 'native-events.csv'):
        events[row['sequence'], row['scene_revision']].append(row)
    grouped = defaultdict(list)
    misses = 0
    for frame in rows(folder / 'slow-frames.csv'):
        if int(frame['native_lost_events']) or int(frame['java_lost_events']):
            raise ValueError('Diagnostic cursor lost events')
        group = events[frame['sequence'], frame['scene_revision']]
        owners = [r for r in group if r['stage'] == 'FrameOwnerExecute']
        if len(owners) != 1:
            misses += 1
            continue
        owner = owners[0]
        begin, duration, tid = map(int, (owner['begin_ns'], owner['inclusive_ns'], owner['thread_id']))
        inclusive, exclusive = partition(group, (begin, begin+duration, tid))
        category = 'long' if int(frame['submit_ns']) >= long_ms * 1e6 else 'ordinary'
        dispatch, = (r for r in group if r['stage'] == 'FrameOwnerDispatch')
        request, dispatch_ns = int(dispatch['begin_ns']), int(dispatch['inclusive_ns'])
        prefix = covered_time((request, request + dispatch_ns),
            [(int(r['begin_ns']), int(r['begin_ns']) + int(r['inclusive_ns'])) for r in group
             if int(r['thread_id']) == tid and r['stage'] == 'ResourcePlan'])
        tlas_pack = [r for r in group if r['stage'] == 'PayloadPack'
                     and r['subject_hex'] == callsite_id('Direct TLAS input rows')]
        grouped[category].append(dict(sequence=int(frame['sequence']), submit=int(frame['submit_ns']),
            owner=duration, cpu=int(owner['thread_cpu_ns']), inclusive=inclusive, exclusive=exclusive,
            tid=tid, dispatch=dispatch_ns, resourcePrefix=prefix,
            tlasExamined=sum(int(r['tasks']) for r in tlas_pack), tlasChanged=sum(int(r['items']) for r in tlas_pack),
            textureCreateMs=sum(int(r['inclusive_ns']) for r in group if r['stage']=='TextureAllocate') / 1e6))
    result = {'unpairedSamples': misses}
    for category, samples in grouped.items():
        def stages(field):
            total = sum((s[field] for s in samples), Counter())
            return {key: round(ns / len(samples) / 1e6, 4) for key, ns in total.most_common()}
        cpu = [s['cpu'] for s in samples if s['cpu'] >= 0]
        result[category] = dict(frames=len(samples), ownerThreads=sorted({s['tid'] for s in samples}),
            submitMs=mean(s['submit'] for s in samples)/1e6, ownerMs=mean(s['owner'] for s in samples)/1e6,
            ownerCpuMs=mean(cpu)/1e6 if cpu else None, dispatchMs=mean(s['dispatch'] for s in samples)/1e6,
            dispatchInsideResourcePrefixMs=mean(s['resourcePrefix'] for s in samples)/1e6,
            inclusiveMs=stages('inclusive'), partitionedMs=stages('exclusive'),
            submissions=[{k:s[k] for k in ('sequence','tlasExamined','tlasChanged','textureCreateMs')} for s in samples])
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('replay', type=Path)
    parser.add_argument('--long-ms', type=float, default=14)
    args = parser.parse_args()
    print(json.dumps(report(args.replay, args.long_ms), indent=2))
