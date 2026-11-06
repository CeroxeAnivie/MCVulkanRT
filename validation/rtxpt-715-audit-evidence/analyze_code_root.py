"""Join v5 scopes with same-thread native PCs; diagnostic run is never an FPS baseline."""
import bisect, collections, csv, hashlib, json, math
from pathlib import Path

HERE=Path(__file__).resolve().parent
ROOT=HERE.parent.parent
CLEAN=ROOT/'run-client/clientGameTest/diagnostics/render-cost/20261105-154407'
PROBE=ROOT/'run-client/clientGameTest/diagnostics/render-cost/715-root-cause'
AUX=ROOT/'build/api-715-root-cause'

def rows(folder,name):
    paths=sorted((p for p in folder.glob(name+'.*') if p.suffix[1:].isdigit()),key=lambda p:int(p.suffix[1:]),reverse=True)+[folder/name]
    for p in paths:
        if p.exists():
            with p.open(encoding='utf-8-sig',newline='') as f:yield from csv.DictReader(f)

def events(folder,tid=None):
    # A reused temporary directory contains an older .2 segment. Explicit native
    # thread and monotonic range filters exclude that prior probe from this run.
    return list({(r['session'],r['scope_id']):r for r in rows(folder,'rtxpt-native-cpu.csv')
                 if r['source']!='incomplete' and (tid is None or r['thread']==str(tid))}.values())

def quantile(values,p):
    return sorted(values)[max(0,math.ceil(len(values)*p)-1)] if values else None

clean=events(CLEAN)
owner=next(r['thread'] for r in clean if r['session']=='2' and r['stage']=='SUBMIT')
clean=[r for r in clean if r['session']=='2' and r['thread']==owner]
updates=list(rows(CLEAN,'scene-updates.csv'))
requests=[]
for sequence in ('1153','1226'):
    es=[r for r in clean if r['sequence']==sequence]
    by=collections.defaultdict(list)
    for e in es:by[e['stage']].append(e)
    request=dict(sequence=sequence,revision=es[0]['revision'],
        sceneUpdate=[r for r in updates if r['submission']==sequence and r['revision']==es[0]['revision']],
        stages={s:dict(calls=len(rs),inclusiveMs=sum(int(r['wall_inclusive_ns']) for r in rs)/1e6,
                       selfMs=sum(int(r['wall_self_ns']) for r in rs)/1e6) for s,rs in by.items()},
        allocations=sorted((r for r in es if r['stage'] in ('BUFFER_ALLOCATE','BLAS_ALLOCATE')),key=lambda r:int(r['wall_self_ns']),reverse=True),
        planReasonCounts=dict(collections.Counter(r['reason'] for r in es if r['stage']=='RESOURCE_PLAN')))
    requests.append(request)

after_initial=[r for r in clean if r['sequence']!='1']
builds=[r for r in after_initial if r['stage'] in ('BLAS_BUILD','BLAS_REFIT')]
alloc=[r for r in after_initial if r['stage']=='BLAS_ALLOCATE']
result=dict(cleanRequests=requests,cleanMobileExecution=dict(
    boundary='Whole movement session after first submit, including warmup; not only formal FrameProbe window',
    buildCalls=sum(r['stage']=='BLAS_BUILD' for r in builds),refitCalls=sum(r['stage']=='BLAS_REFIT' for r in builds),
    blasAllocateCalls=len(alloc),executedBlasPoolHits=sum(bool(int(r['reason'])&512) for r in builds),
    planInflow=sum(r['stage']=='RESOURCE_PLAN' and r['reason']=='1' for r in after_initial),
    planTopology=sum(r['stage']=='RESOURCE_PLAN' and r['reason']=='4' for r in after_initial)))

samples=[json.loads(line) for line in (AUX/'native-stacks.jsonl').read_text(encoding='utf-8-sig').splitlines() if line]
tid=samples[0]['tid'];ts=[r['observed_native_ns'] for r in samples]
probe=[r for r in events(PROBE,tid) if ts[0]<=int(r['start_native_ns'])<=ts[-1]]
compact=list(csv.DictReader((AUX/'jfr-compact.csv').open(encoding='utf-8-sig',newline='')))
gc=[r for r in compact if r['type']=='jdk.GCPhasePause']
anchor=json.loads((AUX/'clock-anchor.json').read_text(encoding='utf-8-sig'))
offset=anchor['epoch_minus_native_ns'];tolerance=anchor['tolerance_ns']
stages={}
for stage in ('BUFFER_ALLOCATE','BLAS_ALLOCATE','IMPORT','RESOURCE_INDEX','PREPARATION','RESOURCE_RETIREMENT'):
    es=sorted((r for r in probe if r['stage']==stage and r['sequence']!='1'),key=lambda r:int(r['wall_inclusive_ns']),reverse=True)
    selected=[];matched=collections.Counter();with_samples=0
    for e in es:
        begin=int(e['start_native_ns']);end=begin+int(e['wall_inclusive_ns'])
        ss=samples[bisect.bisect_left(ts,begin):bisect.bisect_left(ts,end)] if e['thread']==str(tid) else []
        if not ss:continue
        with_samples+=1
        for s in ss:
            for frame in set(s['frames']):
                if any(k in frame for k in ('CreateCommittedResource','NtGdiDdDDICreateAllocation','getMemoryRequirements','GetResourceAllocationInfo','UploadAttributes','vectorToSnorm8')):matched[frame]+=1
        if len(selected)<5:
            selected.append(dict(scope=e,sampleCount=len(ss),
                gcNear=[g for g in gc if int(g['epoch_ns'])<end+offset+tolerance and int(g['epoch_ns'])+int(g['duration_ns'])>begin+offset-tolerance],
                stacks=ss))
    stages[stage]=dict(eventCount=len(es),eventsWithSamples=with_samples,matchingFrames=dict(matched),slowestSampled=selected)
pause=[s['suspend_ns']/1e6 for s in samples]
javastacks=collections.Counter()
for r in compact:
    if r['type']=='jdk.GCPhasePause':continue
    for f in r['stack'].split(';'):
        if f.startswith('top.ceroxe'):javastacks[f]+=1
result['nativeProbe']=dict(pid=samples[0]['pid'],tid=tid,samples=len(samples),
    recordedRangeNativeNs=[ts[0],ts[-1]],samplingSuspendMs=dict(p50=quantile(pause,.5),p95=quantile(pause,.95),maximum=max(pause),sum=sum(pause)),
    clockAnchor=anchor,stages=stages,jfrGcCount=len(gc),jfrGcMaximumMs=max(int(g['duration_ns']) for g in gc)/1e6,
    topJavaFrames=dict(javastacks.most_common(25)),
    scope='Same-thread QPC/native interval join; suspend sampler perturbs timings. Never merged into clean gains. NVIDIA private export-nearest symbols do not identify internal algorithms.')
inputs=[AUX/'native-stacks.jsonl',AUX/'jfr-compact.csv',AUX/'clock-anchor.json',PROBE/'external-root.jfr',AUX/'motion.log']
inputs+=list(CLEAN.glob('rtxpt-native-cpu.csv*'))+list(PROBE.glob('rtxpt-native-cpu.csv*'))+[CLEAN/'scene-updates.csv']
result['inputs']={str(p.relative_to(ROOT)):hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs}
(HERE/'code-root-cause.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print('clean execution',result['cleanMobileExecution'])
print('native samples',len(samples),'suspend ms',result['nativeProbe']['samplingSuspendMs'])
for stage,data in stages.items():
    print(stage,'sampled events',data['eventsWithSamples'])
    for e in data['slowestSampled'][:2]:
        s=e['scope'];print(' ',s['sequence'],s['revision'],int(s['wall_inclusive_ns'])/1e6,'ms; samples',e['sampleCount'],'GC near',len(e['gcNear']))
