"""Compare existing renderer captures without running another benchmark."""
import argparse
import csv
import json
import math
import re
from collections import defaultdict
from pathlib import Path

p=argparse.ArgumentParser(description=__doc__)
p.add_argument('old',type=Path)
p.add_argument('new',type=Path)
p.add_argument('--output',type=Path,required=True)
p.add_argument('--allow-incomplete',action='store_true',help='Report captured windows from a failed run, explicitly marked incomplete')
args=p.parse_args()
def read(d):
    result=json.loads((d/'analysis.json').read_text(encoding='utf-8'))['runs'][0]
    movement=json.loads((d/'movement-analysis.json').read_text(encoding='utf-8'))
    baseline=json.loads(next(d.glob('gpu-baseline-*.json')).read_text(encoding='utf-8-sig'))
    return result,movement,baseline
a,ma,ga=read(args.old)
b,mb,gb=read(args.new)

def motion_issues(directory, run):
    log=(directory/'run.log').read_text(encoding='utf-8-sig',errors='replace')
    lines=[line for line in log.splitlines() if 'MOTION_RESULT: rt=true,' in line]
    if len(lines)!=1:return [f'Expected one RT motion result, found {len(lines)}']
    line=lines[0];issues=[]
    distance=re.search(r'distanceBlocks=(\d+)',line)
    if run['context'].get('movementMode') in ('fast-flight','spectator-fixed-route'):
        if not distance or int(distance.group(1))<64:issues.append('Motion did not cross at least 64 blocks')
    for key in ('waiting','fallback','unexpectedFrames','reused'):
        value=re.search(r'(?<!\w)'+key+r'=(\d+)',line)
        if not value or int(value.group(1))!=0:issues.append(f'{key} was nonzero or unrecorded')
    return issues

for label,directory,run in [('old',args.old,a),('new',args.new,b)]:
    issues=motion_issues(directory,run)
    if issues:p.error(label+' movement window is invalid: '+'; '.join(issues))
if not (a['completed'] and b['completed']) and not args.allow_incomplete:
    p.error('Incomplete capture: use --allow-incomplete to report only captured windows with a failure notice')
def fmt(v):
    return '未捕获' if v is None else f'{v:,.4f}'
def changes(x,y):
    if x is None or y is None:return [fmt(x),fmt(y),'不适用','不适用']
    return [fmt(x),fmt(y),f'{y-x:+,.4f}',f'{(y/x-1)*100:+.2f}%' if x else ('0%' if not y else '不适用')]
same_sources=a['context']['sources']==b['context']['sources']
same_modules={m['module']:m['sha256'] for m in a['context']['modules']}=={m['module']:m['sha256'] for m in b['context']['modules']}
out=['# 热点修复隐藏快飞对照','',
     f'旧：{a["context"]["rendererVersion"]} / {args.old.name}，初始GPU {ga["peak_initial_gpu_percent"]}%。',
     f'新：{b["context"]["rendererVersion"]} / {args.new.name}，初始GPU {gb["peak_initial_gpu_percent"]}%。','',
     f'源码相同：{same_sources}；四模块字节相同：{same_modules}。旧轮完成：{a["completed"]}；新轮完成：{b["completed"]}。隐藏运行。差值是实测观测；若加载工作量或视角不同，不可当等工作量AB收益。',
     '实际配置：'+json.dumps({label:{key:run['context'].get(key) for key in ('worldPreset','benchmarkRenderDistance','movementMode','mode','hidden')} for label,run in [('old',a),('new',b)]},ensure_ascii=False)+'。尺寸、速度、tick数与起终点以各run.log为准；原版260表示不限速，VSync=false。','']
for label, run, movement in [('旧轮', a, ma), ('新轮', b, mb)]:
    interference = movement.get('memory_snapshot_interference', {})
    if interference.get('interference_detected'):
        out.extend([f'{label}内存快照与快飞重叠{interference["overlap_ns"]/1e9:.3f}秒；保留全部帧，FPS和延迟只能作诊断观测，不计算干净优化收益。',''])
for label,directory in [('旧轮',args.old),('新轮',args.new)]:
    loglines=(directory/'run.log').read_text(encoding='utf-8-sig',errors='replace').splitlines()
    checks=[i for i,line in enumerate(loglines) if 'MC_ATLAS_LOOKUP_EQUIVALENCE_OK:' in line]
    if checks:
        starts=[i for i,line in enumerate(loglines) if 'MOTION_START: rt=true' in line]
        ends=[i for i,line in enumerate(loglines) if 'MOTION_RESULT: rt=true' in line]
        inside=sum(any(start<i<end for start in starts for end in ends if end>start) for i in checks)
        out.extend([f'{label}额外启用真实图集oracle：{len(checks)}次图集创建校验，其中{inside}次位于快飞窗口。校验会比对原全表查找；不是每帧常开，但该次开销仍包含在实测FPS和ATLAS统计中，不扣除、不声称两轮诊断开销完全一致。',''])
if not (a['completed'] and b['completed']):
    out.extend(['**整轮未通过。** 仅比较已经完整采集的窗口；后续失败不会改写为完成，未采集的窗口不补零。该报告不能作为完整稳定性验收结论。',''])
    for label,directory,run in [('旧轮',args.old,a),('新轮',args.new,b)]:
        if run['completed']:continue
        log=(directory/'run.log').read_text(encoding='utf-8-sig',errors='replace')
        failures=[line.strip() for line in log.splitlines() if 'bad allocation' in line or 'BUILD FAILED' in line or 'Terrain bridge stopped' in line or 'Timed out waiting for predicate' in line]
        out.extend([label+'失败证据：'+'；'.join(dict.fromkeys(failures)),''])
def table(title,rows,unit='ms'):
    out.extend([f'## {title}','','|项目|旧 '+unit+'|新 '+unit+'|绝对差|百分比|','|---|---:|---:|---:|---:|'])
    out.extend('|'+'|'.join([str(label)]+changes(x,y))+'|' for label,x,y in rows)
    out.append('')
windows=sorted(a['benchmark_windows'].keys()|b['benchmark_windows'].keys())
def metric(run,k,field):return run['benchmark_windows'].get(k,{}).get(field)
table('一、静止与移动FPS',[(k,metric(a,k,'raw_fps'),metric(b,k,'raw_fps')) for k in windows],'FPS')
table('帧间隔',[(k+' / '+n,metric(a,k,'interval_ms').get(f) if metric(a,k,'interval_ms') else None,metric(b,k,'interval_ms').get(f) if metric(b,k,'interval_ms') else None) for k in windows for n,f in [('平均','mean'),('P50','p50'),('P95','p95'),('P99','p99'),('最大','maximum')]])
def work(run,k,pattern):
    text=' '.join(run['benchmark_windows'].get(k,{}).get('details',[]))
    match=re.search(pattern,text)
    return float(match.group(1)) if match else None
rows=[]
for k in windows:
    patterns=[('mesh数',r'meshes=(\d+)'),('三角形',r'triangles=(\d+)')]
    if k=='dynamic-motion-rt':patterns=[('RT区段峰值',r'RTSections=\d+\.\.(\d+)'),('已加载chunk最低',r'loadedChunks=(\d+)'),('末端高度',r'end=Position\[x=[^,]+, y=([^,]+)')]
    for n,pattern in patterns:rows.append((k+' / '+n,work(a,k,pattern),work(b,k,pattern)))
table('实际工作量',rows,'数量')
table('慢帧计数（样本数不同）',[(k+' >'+t+'ms',a['benchmark_windows'].get(k,{}).get('stalls',{}).get(t),b['benchmark_windows'].get(k,{}).get('stalls',{}).get(t)) for k in windows for t in ['16.7','25','33','50','100']],'次')
out.extend(['慢帧按CSV阈值；日志可能用1/60秒或1/30秒而显示16.7/33，临界计数可能相差1。',''])
table('二、修复验证项（实际捕获，不填入其他批次结果）',[
 ('快速飞行位移/格',work(a,'dynamic-motion-rt',r'distanceBlocks=(\d+)'),work(b,'dynamic-motion-rt',r'distanceBlocks=(\d+)')),
 ('移动窗口失败API提交',ma['submit_capture']['failed'],mb['submit_capture']['failed']),
 ('移动窗口旧帧复用',ma['reused_events'],mb['reused_events']),
 ('整轮完成',int(a['completed']),int(b['completed']))],'计数')
out.extend(['具体容量/分配/上传等定向优化收益以本批原生测试报告为准。本工具只填入本次捕获的值，不自动沿用历史微基准数字；整轮未通过仍明确标注。',''])
def kinds(run):
    g=defaultdict(list)
    directory=Path(run['context']['diagnostics'])
    files=sorted((f for f in directory.glob('rtxpt-submits.csv.*') if f.suffix[1:].isdigit()),key=lambda f:int(f.suffix[1:]),reverse=True)+[directory/'rtxpt-submits.csv']
    seen=set()
    for path in files:
        if not path.exists():continue
        with path.open(encoding='utf-8-sig',newline='') as stream:
            for r in csv.DictReader(stream):
                identity=r['session'],r['sequence'],r['scope_id']
                if identity in seen:continue
                seen.add(identity)
                if int(r['sequence'])<=1 or any(r[k]!='false' for k in ['failed','cancelled','truncated']):continue
                g[r['kind']].append(int(r['inclusive_ns'])/1e6)
    return {k:dict(samples=len(v),mean=sum(v)/len(v),p95=sorted(v)[math.ceil(len(v)*.95)-1],maximum=max(v)) for k,v in g.items()}
ka,kb=kinds(a),kinds(b)
table('三、全运行完整API提交（去初始化）',[(k+' / '+n,ka.get(k,{}).get(f),kb.get(k,{}).get(f)) for k in sorted(ka.keys()|kb.keys()) for n,f in [('平均','mean'),('P95','p95'),('最大','maximum')]])
out.extend(['API样本数：'+', '.join(f'{k}={ka.get(k,{}).get("samples",0)}→{kb.get(k,{}).get("samples",0)}' for k in sorted(ka.keys()|kb.keys()))+'。',''])
table('精确快飞完整API提交',[(name+' / '+n,ma[key].get(f),mb[key].get(f)) for name,key in [('全部','submit_ms'),('UPDATE','update_submit_ms'),('owner工作及等待','owner_ms'),('scene apply','scene_apply_ms')] for n,f in [('平均','mean'),('P95','p95'),('最大','maximum')]])
def stages(title,x,y,nested=None):
    for n,f in [('平均','mean'),('P95','p95')]:
        rows=[]
        for k in sorted(x.keys()|y.keys()):
            xv,yv=x.get(k,{}),y.get(k,{})
            if nested:xv,yv=xv.get(nested,{}),yv.get(nested,{})
            rows.append((k,xv.get(f),yv.get(f)))
        table(title+' / '+n,rows)
stages('主线程全部步骤（steady/update有效记录，inclusive）',a['host_stages_ms'],b['host_stages_ms'])
stages('精确快飞主线程步骤（inclusive）',ma['host_stages_ms'],mb['host_stages_ms'],'inclusive')
table('精确快飞主线程独占平均（每个已记录帧）',[(k,ma['host_stages_ms'][k]['self_total_ms']/ma['captured_frames'] if k in ma['host_stages_ms'] else None,mb['host_stages_ms'][k]['self_total_ms']/mb['captured_frames'] if k in mb['host_stages_ms'] else None) for k in sorted(ma['host_stages_ms'].keys()|mb['host_stages_ms'].keys())])
stages('API原生owner全部保留步骤（inclusive）',a['native_owner_stages'],b['native_owner_stages'],'inclusive_ms')
stages('精确快飞GPU步骤',ma['gpu_ms'],mb['gpu_ms'])
out.extend(['平均和P95采用相同筛选口径，不混用costs全程平均与latency末尾2048帧P95。inclusive重叠，不可相加。原生rolling会轮转、slow会覆盖漏组；不能把保留scope平均当每帧耗时。GPU时间戳跨度可能含调度与抢占，不全是shader计算。未捕获不补零。',''])
table('诊断完整性',[(n,ma[n],mb[n]) for n in ['frame_identity_events','captured_frames','missing_frame_rows']]+[(k,int(a['queue_final'][k]),int(b['queue_final'][k])) for k in ['dropped_frame','dropped_gpu','dropped_scene','dropped_native']],'条')
out.extend(['完整FPS来自独立FrameProbe。两轮输入、源码与模块身份、阶段样本数及原始细节保留于analysis.json与movement-analysis.json；GPU基线和隐藏状态见run.json/run.log。','',
 '## 原始证据','',str(args.old.resolve()),str(args.new.resolve()),''])
args.output.parent.mkdir(parents=True,exist_ok=True)
args.output.write_text('\n'.join(out)+'\n',encoding='utf-8')
print(json.dumps(dict(report=str(args.output),lines=len(out),same_sources=same_sources,same_modules=same_modules),ensure_ascii=False))
