"""Compare retained observations, preserving busy-GPU and timing-boundary limits."""
import collections
import csv
import hashlib
import json
import math
import sys
from pathlib import Path

HERE=Path(__file__).resolve().parent
ROOT=HERE.parent.parent
CLEAN='--clean' in sys.argv
PREFIX='clean-' if CLEAN else ''

def rows(folder,name):
    files=sorted((p for p in folder.glob(name+'.*') if p.suffix[1:].isdigit()),key=lambda p:int(p.suffix[1:]),reverse=True)+[folder/name]
    for path in files:
        if path.exists():
            with path.open(encoding='utf-8-sig',newline='') as stream:
                for row in csv.DictReader(stream):
                    if None in row or any(v is None for v in row.values()):raise ValueError(path)
                    yield row

def stats(values):
    values=sorted(values)
    if not values:return {'samples':0}
    return dict(samples=len(values),p50=values[math.ceil(len(values)*.50)-1],p95=values[math.ceil(len(values)*.95)-1],
                p99=values[math.ceil(len(values)*.99)-1],maximum=values[-1])

old=json.loads((HERE.parent/'rtxpt-714-audit-evidence/terrain-analysis.json').read_text(encoding='utf-8-sig'))
result=dict(scope=('Retained 7.1.4 clean DEEP versus new baseline-qualified 7.1.5 windows; historical comparison' if CLEAN else
                   'Retained 7.1.4 clean DEEP versus user-authorized busy-GPU 7.1.5 observations; no clean speedup or FPS target verdict'),
            previous714=dict(gpuBaseline=old['gpu_baseline'],mobileSubmissions=old['sessions']['2']['by_kind_ms'],
                             mobileStages=old['sessions']['2']['owner_scope_wall_ms']),modes={})
for mode in ('deep','summary'):
    path=HERE/(PREFIX+mode+'-analysis.json')
    if not path.exists():continue
    data=json.loads(path.read_text(encoding='utf-8-sig'))
    folder=ROOT/data['recording']
    mode_data=dict(recording=data['recording'],baseline=data['gpu_baseline'],windows=data['benchmark_windows'],sessions={})
    gpu={(r['session'],r['queue'],r['event'],r['sequence'],r['begin_tick']):r for r in rows(folder,'rtxpt-native-gpu.csv')}
    cpu={(r['session'],r['scope_id']):r for r in rows(folder,'rtxpt-native-cpu.csv') if r['source']!='incomplete'}
    flight_status=list(rows(folder,'rtxpt-flight-status.csv'))
    flight=list(rows(folder,'rtxpt-flight-cpu.csv'))
    pressure=list(rows(folder,'rtxpt-pressure.csv'))
    lighting=list(rows(folder,'rtxpt-lighting.csv'))
    for session,current in data['sessions'].items():
        groups=collections.defaultdict(dict)
        for r in gpu.values():
            if r['session']==session and int(r['sequence'])>6:
                groups[(r['queue'],r['native_frame'],r['sequence'])][r['name']]=r
        paired=[g for g in groups.values() if all(n in g for n in ('NativeLightingFrameFull','NativeLightingDispatch','NativeDiffuseGiDLSSRR'))]
        total=sum(float(g['NativeLightingFrameFull']['inclusive_ms']) for g in paired)
        portions={n:100*sum(float(g[n]['inclusive_ms']) for g in paired)/total if total else None
                  for n in ('NativeLightingDispatch','NativeDiffuseGiDLSSRR')}
        ps=[r for r in pressure if r['session']==session]
        fs=[r for r in flight_status if r['session']==session]
        ls=[r for r in lighting if r['session']==session]
        active=[r for r in flight if r['session']==session and r['source']=='incomplete']
        owner_threads={r['thread'] for r in cpu.values() if r['session']==session and r['stage']=='SUBMIT'}
        worst_request_details={}
        for submit in current['worst_submits']:
            selected=[r for r in cpu.values() if r['session']==session and r['sequence']==submit['sequence'] and r['thread'] in owner_threads]
            stages=collections.defaultdict(list)
            for r in selected:stages[r['stage']].append(r)
            worst_request_details[submit['sequence']]={name:dict(calls=len(events),
                inclusiveMs=sum(int(r['wall_inclusive_ns'])/1e6 for r in events),
                selfMs=sum(int(r['wall_self_ns'])/1e6 for r in events),
                maxInclusiveMs=max(int(r['wall_inclusive_ns'])/1e6 for r in events)) for name,events in stages.items()}
        mode_data['sessions'][session]=dict(submissions=current['by_kind_ms'],ownerStages=current['owner_scope_wall_ms'],
            ownerSelfTotalsMs=current['owner_self_total_ms'],pairedGpuSamples=len(paired),gpuSharePercent=portions,
            pressureMax={k:max(int(r[k]) for r in ps) for k in ('pending_releases','referenced_release_bytes','peak_releases','rejected_transfers','oldest_release_ns','oldest_generation_ns','pooled_mesh_bytes','pooled_blas_bytes','pooled_tlas_bytes')} if ps else {},
            lastPressure=ps[-1] if ps else {},maxCpuObserverMissed=max((int(r['missed_since_registration']) for r in fs),default=0),
            maxCpuRingOverwritten=max((int(r['overwritten']) for r in fs),default=0),
            activeStageObservations=dict(collections.Counter(r['stage'] for r in active)),
            actualStatisticsEffective=sorted(set(r['statistics_effective'] for r in ls)),
            sourceRange=[min(int(r['sources']) for r in ls),max(int(r['sources']) for r in ls)] if ls else [],
            worstSubmits=current['worst_submits'],worstSubmitOwnerScopes=current['worst_submit_owner_scopes'],
            worstRequestStageDetails=worst_request_details)
    mode_data['cpuObserverErrors']=[r for r in flight_status if r['error']]
    mode_data['protocolFaults']=data['protocol_faults']
    mode_data['inFlightEvidence']=data['host_stalls']
    result['modes'][mode]=mode_data
off=ROOT/('run-client/clientGameTest/benchmark/api-715-off'+('-clean-20261105' if CLEAN else ''))
result['offWindows']={}
off_baselines=sorted((ROOT/('build/api-715-audit/off'+('-clean-20261105' if CLEAN else ''))).glob('gpu-baseline-*.json'))
result['offBaseline']=json.loads(off_baselines[-1].read_text(encoding='utf-8-sig')) if off_baselines else None
if off.exists():
    for path in off.glob('*.csv'):
        with path.open(encoding='utf-8-sig',newline='') as stream:values=[float(r['interval_ms']) for r in csv.DictReader(stream)]
        result['offWindows'][path.stem]=dict(intervalMs=stats(values),observedFps=len(values)*1000/sum(values),summary=path.with_suffix('.txt').read_text(encoding='utf-8-sig'))
result['inputHashes']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in HERE.glob(PREFIX+'*-analysis.json')}
(HERE/(PREFIX+'hotspot-comparison.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
for mode,data in result['modes'].items():
    for session,s in data['sessions'].items():
        print(json.dumps(dict(mode=mode,session=session,gpuShares=s['gpuSharePercent'],pressure=s['pressureMax'],observerMissed=s['maxCpuObserverMissed']),ensure_ascii=False))
