"""Summarize completed consumer runs without changing their inputs."""
from pathlib import Path
import csv, hashlib, json, math, re
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SCENES = [('谷地','valley-2560x1600-rt'),('移动236格','dynamic-motion-rt'),('山脊','ridge-2560x1600-rt')]
BASE = json.loads((HERE.parent/'rtxpt-715-mc-side-evidence/results.json').read_text(encoding='utf-8-sig'))

def read(path): return path.read_text(encoding='utf-8-sig')
def sha(path):
    with path.open('rb') as stream: return hashlib.file_digest(stream,'sha256').hexdigest()
def rows(folder,name):
    files=sorted((p for p in folder.glob(name+'.*') if p.suffix[1:].isdigit()),key=lambda p:int(p.suffix[1:]),reverse=True)+[folder/name]
    for p in files:
        if p.exists():
            with p.open(encoding='utf-8-sig',newline='') as stream: yield from csv.DictReader(stream)
def stats(values):
    v=sorted(values)
    return dict(samples=len(v),fps=len(v)*1000/sum(v),mean=sum(v)/len(v),
                p50=v[math.ceil(len(v)*.5)-1],p95=v[math.ceil(len(v)*.95)-1],
                p99=v[math.ceil(len(v)*.99)-1],maximum=v[-1],over50=sum(x>50 for x in v))

result=dict(version='7.1.6',baseline='Final 7.1.5 with MC normal/diagnostic fixes; historical, no ABBA',
            runtimeChanges=['rtrenderer_rtxpt.dll','NRD.dll'],modes={},tests={},pending_modes=[])
for mode in ('deep','summary','off'):
    logs=[p for p in (ROOT/'build/api-716-audit').glob(mode+'-*.log') if
          'BUILD SUCCESSFUL' in read(p) or (mode=='deep' and 'MCVULKANRT_COMPLEX_BENCHMARK_OK' in read(p))]
    if not logs:
        result['pending_modes'].append(mode)
        continue
    log=max(logs,key=lambda p:p.stat().st_mtime)
    run=log.stem
    text=read(log)
    folder=ROOT/'run-client/clientGameTest/benchmark'/('api-716-'+run)
    bp=max((ROOT/'build/api-716-audit'/run).glob('gpu-baseline-*.json'),key=lambda p:p.stat().st_mtime)
    baseline=json.loads(read(bp))
    eligible=baseline['absolute_fps_eligible'] and BASE['modes'][mode]['baseline']['absolute_fps_eligible']
    data=dict(log=str(log.relative_to(ROOT)),log_sha256=sha(log),baseline=baseline,
              whole_process_passed='BUILD SUCCESSFUL' in text,
              absolute_fps_comparison_eligible=eligible,windows={},
              java_tool_options=sorted(set(re.findall(r'Picked up JAVA_TOOL_OPTIONS: (.*)',text))),
              functional_markers=[line for line in text.splitlines() if any(x in line for x in
                ('_OK','MC_TERRAIN_FRAMES:','BENCHMARK_FRAME_LIMIT:'))])
    for name,key in SCENES:
        with (folder/(key+'.csv')).open(encoding='utf-8-sig',newline='') as f:
            s=stats([float(r['interval_ms']) for r in csv.DictReader(f)])
        old=BASE['modes'][mode]['windows'][key]
        s['baseline715_fps']=old['fps'];s['baseline715_p95']=old['p95']
        if eligible:
            s['fps_change_percent']=(s['fps']/old['fps']-1)*100
            s['p95_improvement_percent']=(1-s['p95']/old['p95'])*100
        s['run_summary']=read(folder/(key+'.txt'))
        data['windows'][key]=s
    if mode!='off':
        recording=Path(re.search(r'RENDER_COST_DIAGNOSTICS: path=(.*?), level=',text)[1])
        data['recording']=str(recording.relative_to(ROOT))
        health=list(rows(recording,'queue-health.csv'));data['queue_final']=health[-1]
        flight=list(rows(recording,'rtxpt-flight-status.csv'))
        data['observer_missed_max']=max((int(r['missed_since_registration']) for r in flight),default=0)
        analysis=json.loads(read(HERE/(mode+'-analysis.json')))
        data['mobile']=analysis['sessions']['2']
        data['protocol_faults']=analysis['protocol_faults']
        data['arena_snapshots']=data['mobile']['snapshots'].get('rtxpt-arena.csv',{})
        owner=data['mobile']['owner_self_total_ms'];total=sum(v for _,v in owner)
        data['mobile_owner_exclusive_share_percent']=[(k,v/total*100) for k,v in owner]
    data['input_hashes']={str(p.relative_to(ROOT)):sha(p) for p in folder.iterdir() if p.is_file()}
    result['modes'][mode]=data

for p in (ROOT/'build/test-results/test').glob('TEST-*.xml'):
    suite=ET.parse(p).getroot()
    for key in ('tests','failures','errors','skipped'):
        result['tests'][key]=result['tests'].get(key,0)+int(suite.get(key,'0'))
result['native_smoke_marker']=next(line for line in read(ROOT/'build/api-716-audit/native.log').splitlines() if 'MC_NATIVE_LIGHTING_ROUTE_OK' in line)
result['identity']=json.loads(read(HERE/'file-identity.json'))
result['package']=json.loads(read(HERE/'package-identity.json'))
(HERE/'results.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
for mode,d in result['modes'].items():
    print(mode,'initial GPU',d['baseline']['peak_initial_gpu_percent'],'comparison eligible',d['absolute_fps_comparison_eligible'])
    if d['absolute_fps_comparison_eligible']:
        for name,key in SCENES: print(name,d['windows'][key])
    elif mode!='off':print('owner shares',d['mobile_owner_exclusive_share_percent'][:8])
