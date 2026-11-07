"""Read a recovered manual run; preserve originals and disclose truncated tails."""
import argparse, bisect, collections, csv, datetime as dt, hashlib, json, math, re
from pathlib import Path

def stats(v):
    v=sorted(v)
    if not v:return dict(samples=0)
    return dict(samples=len(v),mean=sum(v)/len(v),p50=v[math.ceil(len(v)*.5)-1],
                p95=v[math.ceil(len(v)*.95)-1],p99=v[math.ceil(len(v)*.99)-1],maximum=v[-1])

p=argparse.ArgumentParser(description=__doc__)
p.add_argument('run',type=Path)
p.add_argument('--log-date',required=True)
p.add_argument('--utc-offset',type=float,required=True)
p.add_argument('--report',type=Path)
p.add_argument('--exclude-memory-captures',action='store_true')
a=p.parse_args();d=a.run
source=json.loads((d/'analysis.json').read_text(encoding='utf-8'))['runs'][0]
recording=Path(source['context']['diagnostics'])
tails={Path(r['file']).name:r for r in source['excluded_truncated_tails']};checked=set()
def rows(name):
    paths=sorted((r for r in recording.glob(name+'.*') if r.suffix[1:].isdigit()),key=lambda r:int(r.suffix[1:]),reverse=True)+[recording/name]
    for path in paths:
        if not path.exists():continue
        if path.name not in checked and path.name in source['input_sha256']:
            with path.open('rb') as stream:
                if hashlib.file_digest(stream,'sha256').hexdigest()!=source['input_sha256'][path.name]:raise ValueError(f'Original changed: {path}')
            checked.add(path.name)
        with path.open(encoding='utf-8-sig',newline='') as stream:
            reader=csv.DictReader(stream)
            for r in reader:
                if None in r or any(v is None for v in r.values()):
                    known=tails.get(path.name)
                    if known and known['line']==reader.line_num and next(reader,None) is None:continue
                    raise ValueError(f'Unexpected damaged record: {path}:{reader.line_num}')
                yield r

with (d/'jfr-evidence.csv').open(encoding='utf-8-sig',newline='') as stream:events=list(csv.DictReader(stream))
for r in events:
    r['t']=int(r['epoch_ns']);r['details']=dict(k.split('=',1) for k in r['details'].split(';') if '=' in k)
events.sort(key=lambda r:r['t'])
samples=[];tz=dt.timezone(dt.timedelta(hours=a.utc_offset))
run_text=(d/'run.log').read_text(encoding='utf-8-sig')
captures=[]
for path in d.glob('memory-capture*.json'):
    record=json.loads(path.read_text(encoding='utf-8-sig'))
    captures.append(dict(file=path.name,start=int(dt.datetime.fromisoformat(record['startedUtc']).timestamp()*1e9)-1_000_000_000,
                         end=int(dt.datetime.fromisoformat(record['finishedUtc']).timestamp()*1e9)+1_000_000_000))
for line in run_text.splitlines():
    if 'MANUAL_PLAY:' not in line:continue
    m=re.search(r'^\[(\d\d:\d\d:\d\d)\].*position=\(([^)]+)\).*screen=([^,]+), paused=(true|false).*pendingLightChunks=(\d+)',line)
    if not m:raise ValueError(f'Unrecognized manual sample: {line}')
    stamp=dt.datetime.fromisoformat(a.log_date+'T'+m[1]).replace(tzinfo=tz)
    samples.append(dict(t=int(stamp.timestamp()*1e9),clock=m[1],position=tuple(float(x) for x in m[2].split(',')),screen=m[3],paused=m[4]=='true',pending=int(m[5])))
windows=[]
for left,right in zip(samples,samples[1:]):
    if left['paused']!=right['paused'] or left['screen']!=right['screen']:continue
    if left['paused']:group='paused'
    elif left['screen']=='game':group=('streaming' if left['pending'] or right['pending'] else 'settled')+('_moving' if math.dist(left['position'],right['position'])>.1 else '_still')
    else:continue
    windows.append(dict(start=left['t']+1_000_000_000,end=right['t']-1_000_000_000,group=group,log_from=left['clock'],log_to=right['clock']))
starts=[w['start'] for w in windows]
def group_at(t):
    if a.exclude_memory_captures and any(w['start']<=t<w['end'] for w in captures):return 'capture_overlap'
    i=bisect.bisect_right(starts,t)-1
    return windows[i]['group'] if i>=0 and t<windows[i]['end'] else 'unclassified'
frame_times={}
for r in events:
    if r['type']=='mcvulkanrt.ReuseDecision':frame_times.setdefault(r['details']['frame'],r['t'])
by_id={r['frame']:r for r in rows('frames.csv')};groups=collections.defaultdict(list);fg={};sg={}
for identity,t in frame_times.items():
    if identity not in by_id:continue
    r=by_id[identity];group=group_at(t);fg[identity]=group;sg[r['session'],r['submission']]=group;groups[group].append(r)
host=collections.defaultdict(lambda:collections.defaultdict(list));host_self=collections.defaultdict(collections.Counter)
for r in rows('cpu-stages.csv'):
    g=fg.get(r['frame'])
    if g:host[g][r['stage']].append(int(r['inclusive_ns'])/1e6);host_self[g][r['stage']]+=int(r['self_ns'])/1e6
submits={(r['session'],r['sequence'],r['scope_id']):r for r in rows('rtxpt-submits.csv')};submit_times=collections.defaultdict(lambda:collections.defaultdict(list))
for r in submits.values():
    g=sg.get((r['session'],r['sequence']))
    if g and int(r['sequence'])>1 and all(r[k]=='false' for k in ('failed','cancelled','truncated')):submit_times[g][r['kind']].append(int(r['inclusive_ns'])/1e6)
nr={};native=collections.defaultdict(lambda:collections.defaultdict(list));ns=collections.defaultdict(collections.Counter)
for name in ('rtxpt-native-slow-cpu.csv','rtxpt-native-cpu.csv'):
    for r in rows(name):
        identity=r['session'],r['scope_id']
        if identity in nr or r['source']=='incomplete':continue
        nr[identity]=r;g=sg.get((r['session'],r['sequence']))
        if g:native[g][r['stage']].append(int(r['wall_inclusive_ns'])/1e6);ns[g][r['stage']]+=int(r['wall_self_ns'])/1e6
gpu=collections.defaultdict(lambda:collections.defaultdict(list));seen=set()
for r in rows('rtxpt-native-gpu.csv'):
    identity=tuple(r[k] for k in ('session','queue','event','sequence','begin_tick'))
    if identity in seen:continue
    seen.add(identity);g=sg.get((r['session'],r['sequence']))
    if g:gpu[g][r['name']].append(float(r['inclusive_ms']))
alloc=collections.defaultdict(collections.Counter);sites=collections.defaultdict(collections.Counter);stacks=collections.defaultdict(collections.Counter);parks=collections.defaultdict(list)
packets=[];live={};peak=0;heap=[];gc=[]
for r in events:
    g=group_at(r['t']);v=r['details'];kind=r['type']
    if kind=='jdk.ObjectAllocationSample':
        weight=int(v.get('weight',0));alloc[g][v.get('objectClass','unknown')]+=weight;sites[g][r['stack']]+=weight
    elif kind in ('jdk.ExecutionSample','jdk.NativeMethodSample'):stacks[g,r['thread']][r['stack']]+=1
    elif kind in ('jdk.ThreadPark','jdk.JavaMonitorEnter'):parks[g,r['thread']].append(dict(ms=int(r['duration_ns'])/1e6,stack=r['stack'],t=r['t']))
    elif kind.endswith('.ResourcePacketMemory'):
        live[v['pool']]=int(v['capacityBytes']);peak=max(peak,sum(live.values()));packets.append(dict(t=r['t'],**v,all_pool_capacity=sum(live.values())))
    elif kind=='jdk.GCHeapSummary':heap.append(dict(t=r['t'],**v))
    elif kind=='jdk.GCPhasePause':gc.append(dict(t=r['t'],ms=int(r['duration_ns'])/1e6,**v))
result=dict(completed='BUILD SUCCESSFUL' in run_text,reason='Normal process exit; user closed manual client' if 'BUILD SUCCESSFUL' in run_text else 'Abnormal exit; inspect fatal/run logs',classification='Same pause/screen at both log endpoints; omit 1s at either end. These manual movement windows are not controlled fast-flight AB.',windows=windows,
    memory_capture_intervals=captures,excluded_memory_capture_intervals=a.exclude_memory_captures,
    missing_frame_rows=sorted(set(frame_times)-by_id.keys()),excluded_truncated_tails=list(tails.values()),groups={},
    packet_memory=dict(events=len(packets),peak_all_pool_capacity_bytes=peak,last_pool_capacity=live,peak_used_bytes=max((int(r['usedBytes']) for r in packets),default=0),release_events=sum(r['action']=='RELEASE' for r in packets),timeline=packets),
    heap_timeline=heap,gc_pauses=stats([r['ms'] for r in gc]),gc_timeline=gc,
    caveats=['Allocation weights are cumulative estimates, not retained memory.','Native scopes are incompletely retained; nested CPU/GPU times cannot be summed.','GPU timestamps may include scheduling/preemption. No FPS gain claim against other scenes.'])
for g,fs in groups.items():
    duration=[int(r['previous_interval_ns'])/1e6 for r in fs if int(r['previous_interval_ns'])>0]
    result['groups'][g]=dict(frames=len(fs),fps=1000/(sum(duration)/len(duration)) if duration else None,frame_interval_ms=stats(duration),render_wall_ms=stats([int(r['wall_ns'])/1e6 for r in fs]),render_thread_cpu_ms=stats([int(r['thread_cpu_ns'])/1e6 for r in fs]),
        owner_wall_ms=stats([(int(r['owner_completed_java_ns'])-int(r['owner_started_java_ns']))/1e6 for r in fs if int(r['owner_completed_java_ns'])>0]),owner_cpu_ms=stats([int(r['owner_thread_cpu_ns'])/1e6 for r in fs if int(r['owner_completed_java_ns'])>0]),scene_apply_ms=stats([int(r['owner_scene_apply_ns'])/1e6 for r in fs]),
        host={k:dict(inclusive_ms=stats(v),self_ms_per_frame=host_self[g][k]/len(fs)) for k,v in host[g].items()},submits={k:stats(v) for k,v in submit_times[g].items()},
        native={k:dict(inclusive_ms=stats(v),self_total_ms=ns[g][k]) for k,v in native[g].items()},gpu={k:stats(v) for k,v in gpu[g].items()},allocations_by_class=alloc[g].most_common(12),allocations_by_stack=sites[g].most_common(20),
        stacks={thread:counts.most_common(16) for (group,thread),counts in stacks.items() if group==g},parks={thread:sorted(v,key=lambda r:r['ms'],reverse=True)[:8] for (group,thread),v in parks.items() if group==g})
slow=[]
for r in sorted(submits.values(),key=lambda r:int(r['inclusive_ns']),reverse=True)[:24]:
    scopes=[s for s in nr.values() if s['session']==r['session'] and s['sequence']==r['sequence']]
    slow.append(dict(submit=r,group=sg.get((r['session'],r['sequence'])),top_self=sorted(scopes,key=lambda s:int(s['wall_self_ns']),reverse=True)[:12]))
result['slow_submissions']=slow
total_weight=diagnostic_weight=0
diagnostic_sites=collections.Counter()
for event in events:
    if event['type']!='jdk.ObjectAllocationSample':continue
    weight=int(event['details'].get('weight',0));total_weight+=weight
    if any(part in event['stack'] for part in ('mcvulkanrt.diagnostics.','RtxptDiagnostics.','diagnosticGpuSnapshot','diagnosticMonitorSnapshot')):
        diagnostic_weight+=weight;diagnostic_sites[event['stack']]+=weight
result['allocation_pressure']=dict(total_sample_weight=total_weight,diagnostic_sample_weight=diagnostic_weight,
    diagnostic_percent=100*diagnostic_weight/total_weight if total_weight else None,diagnostic_stacks=diagnostic_sites.most_common(20),
    caveat='Statistical allocation weights over this recording, not live or peak resident memory.')
(d/'manual-crash-analysis.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
if a.report:
    report=['# 人工运行崩溃与慢帧根因','',
        '本轮 manual-rebuild-resources / API 7.2.3。初始GPU0%，正常地形、视距16、创造、允许指令。用户自行操作；窗口1600×1000启动后被用户改成2560×1494。未用computer-use。',
        '2026-11-07 00:48:29（原日志本机时间，UTC+08:00；UTC为2026-11-06 16:48:29）客户端PID35608发生G1 virtual space提交2MiB失败，窗口自行退出。本轮失败，不是稳定性验收通过。一次亮窗授权已经用完，未重开。','',
        '## 一、静止与移动FPS','',
        '|场景|旧FPS|本轮FPS|绝对差|百分比|平均帧间隔ms|P95 ms|样本|',
        '|---|---:|---:|---:|---:|---:|---:|---:|']
    for key,label in [('settled_still','正常静止'),('settled_moving','光源扫描队列为零的人工移动'),('streaming_moving','仍有光源扫描的人工移动'),('paused','暂停菜单（不能代替正常静止）')]:
        g=result['groups'].get(key)
        report.append(f'|{label}|无同条件旧值|'+(f'{g["fps"]:.4f}|不适用|不适用|{g["frame_interval_ms"]["mean"]:.4f}|{g["frame_interval_ms"]["p95"]:.4f}|{g["frames"]}|' if g else '未捕获|不适用|不适用|未捕获|未捕获|0|'))
    report+=['','只取相邻两次5秒日志同为game/非暂停或同为PauseScreen的区间，并各去掉首尾1秒；移动由端点位置变化判定，不能保证区间内每一帧均在移动。不把暂停272FPS当正常场景性能，不与旧amplified快飞或口述200FPS计算收益。未分类区间包含初始化、暂停转换和保守边界，不混入表内。','',
        '## 二、已锁定的问题与修复状态','',
        '|项目|原代码|修改后/状态|绝对差|百分比|',
        '|---|---|---|---|---|',
        '|CPU monitor事件采集|每次重新复制最近8192条，再在Java创建全部对象；下游才过滤ordinal|API 7.3.0正在改真正的native增量poll；尚无客户端收益值|待验证|待验证|',
        '|GPU诊断|持锁格式化CSV，再String.split和parse|API正在改结构化增量读取；保留旧入口兼容|待验证|待验证|',
        '|MC诊断CSV|每个CPU事件拼临时String，RotatingCsv再getBytes生成编码副本|已改复用行缓冲及固定字符缓冲；8项定向测试通过，24.559s/Job峰1.668GB；尚无客户端收益|待客户端验证|待验证|',
        '|旧全量packet解释|此前怀疑512MiB级包峰|本轮8229事件，真实capacity峰6,029,312B/used峰5,975,030B；不能继续用大包归因|不是同场优化对照|不适用|','',
        f'全恢复JFR分配抽样权重合计{total_weight:,}B，诊断调用栈{diagnostic_weight:,}B（{100*diagnostic_weight/total_weight:.2f}%）。这是约4分钟的累计分配估计，绝不是常驻24.96GB。诊断确实制造了大量垃圾和GC压力，但不能据此宣称全部native内存均由诊断占用。','',
        '代码路径：RtxptDiagnostics.monitor维护了Java cursor，但7.2.3 JNI只传afterTrigger；rtxpt_diagnostics.h每次重新复制8192事件和最近1024 submission，decode又重新造对象并排序分布。MC独立flight每100ms和常规writer每250ms各一套monitor，重复放大；慢帧group本身已按trigger增量，不能说慢组全部每次重放。MC的NativeFlightRecorder.write/NativeDiagnosticWriter.writeCpu大串拼接及RotatingCsv.getBytes是另一层可消除分配。','',
        '## 三、步骤延迟','',
        '以下均为本轮光源扫描队列为零的人工移动，2102帧；这仅指pendingLightChunks为零，地形和实体仍可能更新，不是全部加载已结束。旧值没有同条件记录，所以差值/百分比不编造。每行平均和P95来自同一筛选；inclusive重叠，不相加。','',
        '|步骤|旧平均ms|新平均ms|绝对差|百分比|新P95 ms|新P99 ms|最大ms|',
        '|---|---:|---:|---:|---:|---:|---:|---:|']
    g=result['groups']['settled_moving']
    metrics=[('帧间隔',g['frame_interval_ms']),('主线程RT frame',g['render_wall_ms']),('API owner全部工作及等待',g['owner_wall_ms']),('API owner线程CPU（Windows量化）',g['owner_cpu_ms']),('Java场景应用',g['scene_apply_ms']),('API UPDATE',g['submits']['UPDATE'])]
    for key in ['API_JOIN','SCENE_SYNC','BLOCK_LIGHTS','DYNAMIC_LIGHTS','ATLAS','GPU_WAIT','GL_READY_ENQUEUE','COMPOSITE_DRAW']:
        metrics.append((key,g['host'][key]['inclusive_ms']))
    for key in ['NativeLightingFrameFull','NativeLightingUpload','NativeLightingDispatch','NativeLightingEncode','SharedSignalCopy']:
        metrics.append(('GPU '+key,g['gpu'][key]))
    for label,v in metrics:report.append(f'|{label}|无同条件值|{v["mean"]:.4f}|不适用|不适用|{v["p95"]:.4f}|{v["p99"]:.4f}|{v["maximum"]:.4f}|')
    report+=['','DIAGNOSTIC_STATE在发生采集的帧平均2.8843/P95 3.5649ms，每250ms一次，不能当每帧都支出2.8843ms。GPU full是包含上传/AS/排队的跨度，不等于光照shader独占；GPU样本只有1298，不假设覆盖全部2102帧。','',
        '## 已证实的慢帧父链','',
        '- seq9301 UPDATE221.0474ms：SPARSE_REGIONS117.0451/self95.3993ms，线程CPU self93.75ms；区域发布20.3097ms/36,875项，SPARSE_QUERY_PREPARATION23.6760ms/610,872项，SPARSE_UPLOAD35.8211ms。此处是真实区域更新CPU热点，不是全归GPU或诊断；父子范围不能相加。',
        '- 该批610,872是脏节点记录，不是live灯数。RetainedLightTree的refit/rotate沿祖先直接dirty.push_back，PrepareQueryNodes先复制dirtyNodes，再sort/unique并按高度排序，重复记录直到此处才去重。区域层对拓扑变化传播epoch、生成Coverage并逐cell查哈希/修改成员链；RemoveRoot还在每cell线性find。已有bounds-only成员复用和覆盖对称差，不能误写成每次全量重建。此代码路径解释可重复维护工作，但尚无该循环单独的修后收益。',
        '- seq12250 UPDATE67.7299ms：STAGING_ALLOCATE单次27.8628ms/1MiB，RESOURCE_INDEX5.8914ms/5,374项，SPARSE_REGIONS7.1682ms。此提交落在保守分段外，单列为全程慢帧证据，不能冒充上表移动窗口平均。',
        '- 稳定移动主线程API_JOIN平均15.2991/P95 34.4539ms；owner线程CPU平均12.8152ms（计时15.625ms量化），不是单纯线程没调度。暂停owner平均0.8156ms，活动UPDATE平均12.3867ms说明场景变化链仍是大头。','',
        '## 修复措施与状态','',
        '- CPU重复历史：通用Monitor.poll传event/submission/slow三游标，只复制未读记录，保留旧snapshot/独立reader/遗漏统计。API 7.3.0 Java定向与原生合同已过，最终专项和发布尚在验证。',
        '- GPU CSV往返：结构化环和primitive增量packet，文本只在最终写出时生成；不降采样。源码已实现，真实GPU专项待结果。',
        '- MC行分配：复用StringBuilder和固定char[]，直接计UTF-8字节。8项检查通过；增量接线第9项待最终7.3.0Local后编译。',
        '- 区域长尾：下一批在变更产生处按节点/代次去重，并针对覆盖/删链/发布优化，保持删除复用和本帧语义；尚未实施，不报收益。',
        '- 内存预算：先清诊断分配，再补native容量分类，只有确实空闲才回收；不提高保护上限。额外native驻留尚未完整归因，不能宣称闪退修好。',
        '7.3.0新增公开接口，按SemVer升兼容次版本。源码/工具/文档先GitHub，再Maven Local；尚无修后MC FPS。','',
        '## 闪退触发条件和未闭合部分','',
        'fatal为GC Thread#1扩展G1时2MiB提交失败，Job进程树提交峰9,519,140,864B，包装器保护为9.5e9B；最后客户端private8,600,768,512B/working set5,221,859,328B。任务管理器内存仍用working set口径，不能用private替代。父wrapper另有Stack overflow/0xC00000FD，不覆盖客户端明确的G1 fatal。',
        'fatal系统物理空闲10764M、可用页文件11947M，整机仍有余量；包装器设置JOB_MEMORY=9.5e9B。本次触发是验收进程树提交预算贴顶后G1申请失败，不能改称整机物理RAM耗尽或GPU OOM；不提高保护掩盖占用问题。',
        'JFR最后完整GC后heapUsed1,482,292,616B，崩前GC前3,086,613,896B；fatal堆committed3,177,185,280B。全程271个GC pause，平均4.2491/P95 9.8550/max22.3106ms。大量临时分配解释一部分扩堆/GC压力，但还没把额外native提交逐项对齐。',
        '原生arena末939,524,096B，leased558,759,936B/free380,764,160B；free含页内空洞，不等于全部可释放。上传驻留约33MB；packet峰约6MB；payload_bytes/buffer_capacity_bytes是累计工作量，不是live。属性GPU buffer只增不缩确实存在，但缺少当前容量，不能编成数GB根因。',
        '结论：低FPS主要等待链、区域慢帧和诊断重复复制的代码根因已锁定；闪退的直接触发已确定，总驻留内存的完整分账尚未闭合，不能宣称所有闪退已修好。','',
        '## 数据完整性','',
        f'JFR五分片已恢复。原始CSV未改；显式排除{len(tails)}个文件各1条最后截断行，详情见manual-crash-analysis.json。诊断队列末四类dropped均0，不代表fatal后文件完整。JFR帧身份与frames.csv交集之外还有{len(result["missing_frame_rows"])}帧未落CSV，不能补零或宣称全覆盖。',
        '本轮没有正常静止控制窗，也没有同条件旧版对照；没有重新启动客户端。','',
        '原始证据：'+str(d.resolve()),'']
    rendered='\n'.join(report)
    # Later verified repairs are not measurements of this crashed run. Preserve that
    # appendix rather than replacing its completed checks with the initial plan.
    if a.report.exists():
        previous=a.report.read_text(encoding='utf-8-sig')
        begin=previous.find('## 诊断修复的定向实测\n')
        end=previous.find('## 闪退触发条件和未闭合部分\n',begin)
        target=rendered.find('## 修复措施与状态\n')
        target_end=rendered.find('## 闪退触发条件和未闭合部分\n',target)
        if min(begin,end,target,target_end)>=0:
            rendered=rendered[:target]+previous[begin:end]+rendered[target_end:]
    a.report.parent.mkdir(parents=True,exist_ok=True);a.report.write_text(rendered,encoding='utf-8')
print(json.dumps(dict(output=str(d/'manual-crash-analysis.json'),groups={k:dict(frames=v['frames'],fps=v['fps'],interval=v['frame_interval_ms'],owner=v['owner_wall_ms']) for k,v in result['groups'].items()},packet={k:v for k,v in result['packet_memory'].items() if k!='timeline'},gc=result['gc_pauses']),ensure_ascii=False))
