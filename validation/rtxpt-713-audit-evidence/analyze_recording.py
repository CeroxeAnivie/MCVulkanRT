"""Offline analysis of completed recordings; never starts a renderer or changes inputs."""
import collections
import csv
import hashlib
import json
import math
import pathlib
import sys

root = pathlib.Path(__file__).resolve().parents[2]
recording = root / sys.argv[1]
destination = pathlib.Path(__file__).parent / 'terrain-analysis.json'

def rows(name):
    result = []
    # Rotated segments have the highest suffix first; the unsuffixed file is newest.
    paths = sorted(recording.glob(name + '.*'), key=lambda p: int(p.suffix[1:]), reverse=True)
    paths += [recording / name]
    for path in paths:
        if path.exists():
            with path.open(encoding='utf-8-sig', newline='') as stream:
                for row in csv.DictReader(stream):
                    if None in row or any(value is None for value in row.values()):
                        raise ValueError(f'Malformed or incomplete CSV row: {path}')
                    result.append(row)
    return result

def stats(values):
    values = sorted(values)
    if not values:
        return {'samples': 0}
    return dict(samples=len(values), total=sum(values), p50=values[math.ceil(len(values)*.5)-1],
                p95=values[math.ceil(len(values)*.95)-1], p99=values[math.ceil(len(values)*.99)-1],
                maximum=values[-1], over16_7ms=sum(x>16.7 for x in values),
                over50ms=sum(x>50 for x in values), over100ms=sum(x>100 for x in values),
                over1s=sum(x>1000 for x in values))

submits = list({(row['session'],row['sequence'],row['scope_id']): row for row in rows('rtxpt-submits.csv')}.values())
completed_cpu = list({(r['session'],r['scope_id']):r for r in rows('rtxpt-native-cpu.csv') if r['source']!='incomplete'}.values())
gpu = list({(r['session'],r['queue'],r['event'],r['sequence'],r['begin_tick'],r['end_tick']):r for r in rows('rtxpt-native-gpu.csv')}.values())
report = {'recording':str(recording.relative_to(root)), 'diagnostics':'DEEP; controlled hidden-window sample', 'sessions':{}}
for session in sorted({r['session'] for r in submits}, key=int):
    current = [r for r in submits if r['session']==session]
    valid = [r for r in current if r['failed']=='false' and r['cancelled']=='false' and r['truncated']=='false']
    after_initial = [r for r in valid if int(r['sequence'])>1]
    kinds = collections.defaultdict(list)
    for r in after_initial:
        kinds[r['kind']].append(int(r['inclusive_ns'])/1e6)
    cpu = [r for r in completed_cpu if r['session']==session and int(r['sequence'])>1]
    owners = {r['thread'] for r in cpu if r['stage']=='SUBMIT'}
    rank = collections.Counter()
    scopes = collections.defaultdict(list)
    for r in cpu:
        if r['thread'] in owners:
            rank[r['stage']] += int(r['wall_self_ns'])/1e6
            scopes[r['stage']].append(int(r['wall_inclusive_ns'])/1e6)
    gpu_scopes = collections.defaultdict(list)
    for r in gpu:
        if r['session']==session and int(r['sequence'])>6:
            gpu_scopes[r['name']].append(float(r['inclusive_ms']))
    snapshots = {}
    for name in ('rtxpt-preparation.csv','rtxpt-lighting.csv','rtxpt-resources.csv','rtxpt-submit-stages.csv'):
        records=[r for r in rows(name) if r['session']==session]
        if records:
            snapshots[name] = {'first': records[0], 'last': records[-1]}
    report['sessions'][session] = {
        'all_submissions':len(current), 'failed_or_incomplete':len(current)-len(valid),
        'after_initial_submit_ms':stats([int(r['inclusive_ns'])/1e6 for r in after_initial]),
        'submit_by_kind_ms':{k:stats(v) for k,v in kinds.items()},
        'owner_self_rank_ms':rank.most_common(18), 'cpu_scopes_ms':{k:stats(v) for k,v in scopes.items()},
        'gpu_scopes_ms':{k:stats(v) for k,v in gpu_scopes.items()}, 'snapshots':snapshots,
        'worst_submissions':sorted(after_initial,key=lambda r:-int(r['inclusive_ns']))[:8]}
frames=rows('frames.csv')
phases=collections.defaultdict(list)
for row in frames:
    phases[row['phase']].append(int(row['wall_ns'])/1e6)
report['frame_wall_ms_by_phase']={k:stats(v) for k,v in phases.items()}
report['phase_rule']='Native/disabled and fallback/waiting frames are excluded from active RT steady/update phases.'
report['baseline']=json.loads((recording/'gpu-baseline.json').read_text(encoding='utf-8-sig'))
report['inputs']={p.name:hashlib.file_digest(p.open('rb'),'sha256').hexdigest() for p in sorted(recording.iterdir()) if p.is_file()}
destination.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
for session,value in report['sessions'].items():
    print('session',session,'after_initial_submit_ms',value['after_initial_submit_ms'])
    print('owner_self_rank_ms',value['owner_self_rank_ms'][:6])
    print('gpu_scopes_ms',value['gpu_scopes_ms'])
print('frame_wall_ms_by_phase',report['frame_wall_ms_by_phase'])
