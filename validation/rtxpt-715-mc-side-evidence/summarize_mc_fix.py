"""Completed MC fix runs only. Keep original baselines and recordings immutable."""
from pathlib import Path
import csv, hashlib, json, math, re
import xml.etree.ElementTree as ET

HERE=Path(__file__).resolve().parent
ROOT=HERE.parent.parent
TAG='mc-side-20261105'
SCENES=[('谷地','valley-2560x1600-rt','1'),('移动236格','dynamic-motion-rt','2'),('山脊','ridge-2560x1600-rt','4')]

def rows(folder,name):
    paths=sorted((p for p in folder.glob(name+'.*') if p.suffix[1:].isdigit()),key=lambda p:int(p.suffix[1:]),reverse=True)+[folder/name]
    for p in paths:
        if p.exists():
            with p.open(encoding='utf-8-sig',newline='') as f:yield from csv.DictReader(f)

def stats(v):
    v=sorted(v)
    return dict(samples=len(v),fps=len(v)*1000/sum(v),mean=sum(v)/len(v),
                p50=v[math.ceil(len(v)*.5)-1],p95=v[math.ceil(len(v)*.95)-1],p99=v[math.ceil(len(v)*.99)-1],maximum=v[-1],over50=sum(x>50 for x in v))

old715=json.loads((HERE.parent/'rtxpt-715-audit-evidence/clean-hotspot-comparison.json').read_text(encoding='utf-8-sig'))
old714=json.loads((HERE.parent/'rtxpt-714-audit-evidence/terrain-analysis.json').read_text(encoding='utf-8-sig'))
result={'modes':{},'tests':{},'source_files':{}}
for mode,run in [('deep','deep'),('summary','summary'),('off','off')]:
    log=ROOT/f'build/api-715-audit/{run}-{TAG}.log'
    text=log.read_text(encoding='utf-8-sig')
    assert 'BUILD SUCCESSFUL' in text,log
    folder=ROOT/f'run-client/clientGameTest/benchmark/api-715-{run}-{TAG}'
    baselines=sorted((ROOT/f'build/api-715-audit/{run}-{TAG}').glob('gpu-baseline-*.json'))
    baseline=json.loads(baselines[-1].read_text(encoding='utf-8-sig'))
    data=dict(baseline=baseline,windows={},terrain_frames=[dict(zip(['source','prepared','captured','split','bytes'],map(int,m))) for m in re.findall(r'MC_TERRAIN_FRAMES: sourceVertices=(\d+), preparedVertices=(\d+), capturedNormals=(\d+), splitVertices=(\d+), preparedBytes=(\d+)',text)])
    for name,key,session in SCENES:
        with (folder/(key+'.csv')).open(encoding='utf-8-sig',newline='') as f:s=stats([float(r['interval_ms']) for r in csv.DictReader(f)])
        old=old715['offWindows'][key] if mode=='off' else old715['modes'][mode]['windows'][key]
        s['before715_fps']=old['observedFps'] if mode=='off' else old['fps']
        s['before715_p95']=(old['intervalMs'] if mode=='off' else old['interval_ms'])['p95']
        s['fps_change_percent']=(s['fps']/s['before715_fps']-1)*100
        s['p95_improvement_percent']=(1-s['p95']/s['before715_p95'])*100
        if mode=='deep':
            previous=old714['benchmark_windows'][key]
            s['before714_fps']=previous['fps'];s['vs714_fps_percent']=(s['fps']/previous['fps']-1)*100
        s['run_summary']=(folder/(key+'.txt')).read_text(encoding='utf-8-sig')
        data['windows'][key]=s
    if mode!='off':
        match=re.search(r'RENDER_COST_DIAGNOSTICS: path=(.*?), level=',text)
        recording=Path(match[1]);data['recording']=str(recording.relative_to(ROOT))
        health=list(rows(recording,'queue-health.csv'));data['queue_final']=health[-1]
        status=list(rows(recording,'rtxpt-flight-status.csv'))
        data['cpu_observer_missed_max']=max((int(r['missed_since_registration']) for r in status),default=0)
        data['cpu_observer_errors']=[r for r in status if r['error']]
        data['scene_attributes']=list(rows(recording,'scene-updates.csv'))
        data['diagnostic_control_passed']='MC_DIAGNOSTICS_OFF_OK:' in text
        analysis=json.loads((HERE/(mode+'-analysis.json')).read_text(encoding='utf-8-sig'))
        data['mobile']=analysis['sessions']['2']
    data['input_hashes']={str(p.relative_to(ROOT)):hashlib.sha256(p.read_bytes()).hexdigest() for p in folder.iterdir() if p.is_file()}
    data['log_sha256']=hashlib.sha256(log.read_bytes()).hexdigest()
    result['modes'][mode]=data

for p in (ROOT/'build/test-results/test').glob('TEST-*.xml'):
    e=ET.parse(p).getroot()
    for key in ('tests','failures','errors','skipped'):result['tests'][key]=result['tests'].get(key,0)+int(e.get(key,'0'))
for rel in ['bridge/TerrainVertexFrames.java','bridge/TerrainMesh.java','mixin/TerrainNormalBuilderMixin.java','mixin/TerrainAlbedoMeshMixin.java','renderer/MeshConverter.java','diagnostics/RenderCosts.java']:
    p=ROOT/'src/main/java/top/ceroxe/mcvulkanrt'/rel
    result['source_files'][str(p.relative_to(ROOT))]=hashlib.sha256(p.read_bytes()).hexdigest()
p=ROOT/'build/libs/mcvulkanrt-1.0.0.jar'
result['jar_sha256']=hashlib.sha256(p.read_bytes()).hexdigest()
(HERE/'results.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
for mode,data in result['modes'].items():
    print(mode,data['baseline']['peak_initial_gpu_percent'])
    for name,key,_ in SCENES:
        w=data['windows'][key]
        print(name,round(w['fps'],2),round(w['fps_change_percent'],2),'p95',round(w['p95'],3),'over50',w['over50'])
    if mode!='off':
        print('queue',data['queue_final'],'observer_missed',data['cpu_observer_missed_max'])
        for stage in ['IMPORT','RESOURCE_INDEX','ACCELERATION','UPLOAD','BUFFER_ALLOCATE','BLAS_ALLOCATE','RESOURCE_RETIREMENT']:
            print(stage,data['mobile']['owner_scope_wall_ms'].get(stage))
        print('update',data['mobile']['by_kind_ms'].get('UPDATE'))
