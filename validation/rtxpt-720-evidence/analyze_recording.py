"""Compare recorded DEEP runs; never changes recordings or launches renderers."""
import collections
import csv
import hashlib
import json
import math
from pathlib import Path
import sys

root = Path(__file__).resolve().parents[2]
recording = root / sys.argv[1]
benchmark = root / sys.argv[2]
destination = Path(__file__).with_name(sys.argv[3] + '-analysis.json')

def rows(name):
    files = sorted((p for p in recording.glob(name + '.*') if p.suffix[1:].isdigit()),
                   key=lambda p: int(p.suffix[1:]), reverse=True)
    files += [recording / name]
    for file in files:
        if file.exists():
            with file.open(encoding='utf-8-sig', newline='') as stream:
                for row in csv.DictReader(stream):
                    if None in row or any(v is None for v in row.values()):
                        raise ValueError(f'Incomplete CSV: {file}')
                    yield row

def stats(values):
    values = sorted(values)
    if not values:
        return dict(samples=0)
    return dict(samples=len(values), mean=sum(values)/len(values),
                p50=values[math.ceil(len(values)*.5)-1], p95=values[math.ceil(len(values)*.95)-1],
                p99=values[math.ceil(len(values)*.99)-1], maximum=values[-1],
                stalls={str(t): sum(v>t for v in values) for t in (5.56,16.7,33,50,100,1000)})

report = dict(recording=str(recording.relative_to(root)), sessions={})
report['gpu_baseline'] = json.loads((recording/'gpu-baseline.json').read_text(encoding='utf-8-sig'))
report['scope'] = (sys.argv[3] + '; no signal reuse; '
    + ('initial GPU <=10%; historical sequential comparison' if report['gpu_baseline']['absolute_fps_eligible']
       else 'other GPU work allowed by user; absolute FPS ineligible')
    + '; startup separated; nested GPU scopes overlap')
cpu = {}
for filename in ('rtxpt-native-cpu.csv', 'rtxpt-native-slow-cpu.csv'):
    for row in rows(filename):
        if row['source'] == 'incomplete':
            continue
        key = row['session'], row['scope_id']
        if key not in cpu or row['source'] == 'slow':
            cpu[key] = row
parent_stage = {(r['session'], r['scope_id']): r['stage'] for r in cpu.values()}
gpu = {(r['session'],r['queue'],r['event'],r['sequence'],r['begin_tick']):r for r in rows('rtxpt-native-gpu.csv')}
submits = {(r['session'],r['sequence'],r['scope_id']):r for r in rows('rtxpt-submits.csv')}
for session in sorted({r['session'] for r in submits.values()},key=int):
    current=[r for r in submits.values() if r['session']==session]
    good=[r for r in current if r['failed']=='false' and r['cancelled']=='false' and r['truncated']=='false']
    regular=[r for r in good if int(r['sequence'])>1]
    by_kind=collections.defaultdict(list)
    for r in regular:by_kind[r['kind']].append(int(r['inclusive_ns'])/1e6)
    native=[r for r in cpu.values() if r['session']==session and int(r['sequence'])>1]
    owners={r['thread'] for r in native if r['stage']=='SUBMIT'}
    self_total=collections.Counter();scope_wall=collections.defaultdict(list);scope_cpu=collections.defaultdict(list)
    stage_work=collections.defaultdict(lambda: dict(events=0,items=0,bytes=0))
    for r in native:
        if r['thread'] in owners:
            stage = r['stage']
            if stage == 'UPLOAD' and parent_stage.get((session,r['parent_scope_id'])) == 'FRAME':
                stage = 'SDK_TLAS_UPLOAD'
            self_total[stage]+=int(r['wall_self_ns'])/1e6
            scope_wall[stage].append(int(r['wall_inclusive_ns'])/1e6)
            if int(r['thread_cpu_ns'])>=0:scope_cpu[stage].append(int(r['thread_cpu_ns'])/1e6)
            stage_work[stage]['events']+=1
            stage_work[stage]['items']+=int(r['items'])
            stage_work[stage]['bytes']+=int(r['bytes'])
    scopes=collections.defaultdict(list)
    for r in gpu.values():
        if r['session']==session and int(r['sequence'])>6:scopes[r['name']].append(float(r['inclusive_ms']))
    snapshots={}
    for name in ('rtxpt-maintenance.csv','rtxpt-resources.csv','rtxpt-preparation.csv','rtxpt-lighting.csv','rtxpt-native-status.csv','rtxpt-arena.csv'):
        data=[r for r in rows(name) if r['session']==session]
        if data:snapshots[name]=dict(first=data[0],last=data[-1])
    report['sessions'][session]=dict(submissions=len(current),failed_or_incomplete=len(current)-len(good),
        after_initial_submit_ms=stats([int(r['inclusive_ns'])/1e6 for r in regular]),
        by_kind_ms={k:stats(v) for k,v in by_kind.items()},
        owner_self_total_ms=self_total.most_common(),
        owner_scope_wall_ms={k:stats(v) for k,v in scope_wall.items()},
        owner_scope_thread_cpu_ms={k:stats(v) for k,v in scope_cpu.items()},
        owner_stage_work=stage_work,
        gpu_scopes_after_sequence6_ms={k:stats(v) for k,v in scopes.items()},snapshots=snapshots,
        worst_submits=sorted(regular,key=lambda r:-int(r['inclusive_ns']))[:6])
    report['sessions'][session]['worst_submit_owner_scopes']={r['sequence']:sorted(
        [e for e in native if e['sequence']==r['sequence'] and e['thread'] in owners],
        key=lambda e:-int(e['wall_self_ns']))[:12] for r in report['sessions'][session]['worst_submits']}

host=list(rows('frames.csv'));phase={r['frame']:r['phase'] for r in host}
report['host_wall_ms_by_phase']={p:stats([int(r['wall_ns'])/1e6 for r in host if r['phase']==p]) for p in set(phase.values())}
host_rank=collections.defaultdict(collections.Counter)
host_stages=list(rows('cpu-stages.csv'))
for r in host_stages:host_rank[phase.get(r['frame'],'missing_frame')][r['stage']]+=int(r['self_ns'])/1e6
report['host_self_total_ms_by_phase']={p:c.most_common(10) for p,c in host_rank.items()}
report['host_stage_inclusive_ms_by_phase']={p:{s:stats([int(r['inclusive_ns'])/1e6 for r in host_stages if phase.get(r['frame'],'missing_frame')==p and r['stage']==s])
    for s in ('ADMISSION','GPU_WAIT','SCENE_SYNC','MESH_CONVERT','FRAME')} for p in set(phase.values())}
report['host_longest_frames']=sorted(host,key=lambda r:-int(r['wall_ns']))[:10]
protocol={};faults=[]
for r in rows('rtxpt-protocol.csv'):
    token=r['token'];ordinal=int(r['ordinal'])
    p=protocol.setdefault(token,dict(events=0,first_ordinal=ordinal,last_ordinal=ordinal-1,observer_gaps=0,max_poll_ms=0,native_ring_overwritten=0))
    if ordinal>p['last_ordinal']:
        p['observer_gaps']+=ordinal-p['last_ordinal']-1;p['events']+=1;p['last_ordinal']=ordinal
    p['max_poll_ms']=max(p['max_poll_ms'],int(r['poll_ns'])/1e6)
    p['native_ring_overwritten']=max(p['native_ring_overwritten'],int(r['overwritten']))
    if r['error']!='0' and len(faults)<32:faults.append(r)
report['protocol']=protocol;report['protocol_faults']=faults;report['host_stalls']=list(rows('host-stalls.csv'))
report['scene_transaction_count']=len(list(rows('scene-updates.csv')))
report['queue_final']=list(rows('queue-health.csv'))[-1]
report['flight_max_missed']=max((int(r['missed_since_registration']) for r in rows('rtxpt-flight-status.csv')),default=0)
sys.path.insert(0, str(root/'tools'))
from renderer_scope_analysis import slow_scope_groups as validate_slow_groups
slow_scope_groups=validate_slow_groups(rows, submits)
report['slow_scope_groups']=slow_scope_groups
report['delete_only_submits']=[]
for change in rows('scene-updates.csv'):
    if int(change['removals'])==0 or int(change['mesh_upserts']) or int(change['instance_upserts']):
        continue
    matching=[r for r in submits.values() if r['session']==change.get('session') and r['sequence']==change['submission'] and r['revision']==change['revision']
              and not any(r[k]=='true' for k in ('failed','cancelled','truncated'))]
    if len(matching)!=1:
        continue
    request=matching[0]
    scopes=[r for r in cpu.values() if r['session']==request['session'] and r['sequence']==request['sequence']]
    owner=next((r['thread'] for r in scopes if r['stage']=='SUBMIT'),None)
    stages=collections.defaultdict(list)
    for r in scopes:
        if r['thread']==owner:
            stage=r['stage']
            if stage=='UPLOAD' and parent_stage.get((r['session'],r['parent_scope_id']))=='FRAME':
                stage='SDK_TLAS_UPLOAD'
            stages[stage].append(r)
    report['delete_only_submits'].append(dict(session=request['session'],sequence=request['sequence'],revision=request['revision'],
        change=change,submit_ms=int(request['inclusive_ns'])/1e6,
        stages={k:dict(events=len(v),inclusive_ms=sum(int(x['wall_inclusive_ns']) for x in v)/1e6,
                       self_ms=sum(int(x['wall_self_ns']) for x in v)/1e6,
                       bytes=sum(int(x['bytes']) for x in v)) for k,v in stages.items()}))
report['benchmark_windows']={}
for file in sorted(benchmark.glob('*.csv')):
    with file.open(encoding='utf-8-sig',newline='') as stream:intervals=[float(r['interval_ms']) for r in csv.DictReader(stream)]
    report['benchmark_windows'][file.stem]=dict(interval_ms=stats(intervals),fps=len(intervals)*1000/sum(intervals),
        scene_and_run=file.with_suffix('.txt').read_text(encoding='utf-8-sig').splitlines())
report['inputs']={str(p.relative_to(root)):hashlib.file_digest(p.open('rb'),'sha256').hexdigest()
    for p in sorted(recording.iterdir()) if p.is_file()}
report['benchmark_inputs']={p.name:hashlib.file_digest(p.open('rb'),'sha256').hexdigest() for p in sorted(benchmark.iterdir()) if p.is_file()}
destination.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
for session,v in report['sessions'].items():
    print(json.dumps(dict(session=session,submit=v['after_initial_submit_ms'],owner_rank=v['owner_self_total_ms'][:6],
        gpu={k:s for k,s in v['gpu_scopes_after_sequence6_ms'].items() if 'NativeLighting' in k or 'RR' in k}),ensure_ascii=False))
print(json.dumps(dict(protocol=protocol,faults=len(faults),host_stalls=len(report['host_stalls'])),ensure_ascii=False))
