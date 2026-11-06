"""Build a new report from completed, baseline-qualified windows only."""
import hashlib
import json
from pathlib import Path

HERE=Path(__file__).resolve().parent
ROOT=HERE.parent.parent
data=json.loads((HERE/'clean-hotspot-comparison.json').read_text(encoding='utf-8-sig'))
old=json.loads((HERE.parent/'rtxpt-714-audit-evidence/terrain-analysis.json').read_text(encoding='utf-8-sig'))
assert all(data['modes'][mode]['baseline']['absolute_fps_eligible'] for mode in ('deep','summary'))
assert data['offBaseline']['absolute_fps_eligible']
scenes=[('谷地','valley-2560x1600-rt','1'),('移动236格','dynamic-motion-rt','2'),('山脊','ridge-2560x1600-rt','4')]
lines=['# 7.1.5 GPU空闲后完整性能重测与7.1.4收益表','',
       '2026-11-05。用户要求立即结束旧任务、重测全部性能窗口。本次重新运行 DEEP／SUMMARY／OFF 的完整谷地、236格移动、山脊；此前受干扰结果单独保留，不混入下表。功能检查已经完成，不重复跑彩灯和离屏正确性。', '',
       '## 条件与判定口径','',
       '驱动621.01，隐藏2560×1600宿主、1280×800双HDR、真实GI RR、GI2／6格／0.35、介质与FG关闭、严格预编译、禁用signal reuse；原版260无上限、VSync关闭、throttle=NONE。与7.1.4历史干净DEEP使用同seed、视距与路径。动态实体／网格数量有小幅差异，属于历史同配置对照，没有同期ABBA。', '',
       '|重测模式|初始GPU峰值|正式场景|', '|---|---:|---|']
for mode in ('deep','summary'):
    lines.append(f"|{mode.upper()}|{data['modes'][mode]['baseline']['peak_initial_gpu_percent']:.0f}%|谷地／移动／山脊|")
lines.append(f"|OFF|{data['offBaseline']['peak_initial_gpu_percent']:.0f}%|谷地／移动／山脊|")
lines+=['','## 对比7.1.4：相同DEEP配置','',
        'FPS收益为新／旧−1；P95帧耗时改善为1−新／旧，正值更好。7.1.4基线初始GPU为0%。', '',
        '|场景|7.1.4 FPS|7.1.5 FPS|FPS收益|旧P95帧ms|新P95帧ms|P95改善|',
        '|---|---:|---:|---:|---:|---:|---:|']
comparison=[]
for name,key,session in scenes:
    before=old['benchmark_windows'][key];after=data['modes']['deep']['windows'][key]
    fps_delta=(after['fps']/before['fps']-1)*100
    p95_delta=(1-after['interval_ms']['p95']/before['interval_ms']['p95'])*100
    comparison.append(dict(scene=name,oldFps=before['fps'],newFps=after['fps'],fpsChangePercent=fps_delta,
                           oldP95Ms=before['interval_ms']['p95'],newP95Ms=after['interval_ms']['p95'],p95ImprovementPercent=p95_delta))
    lines.append(f"|{name}|{before['fps']:.2f}|{after['fps']:.2f}|{fps_delta:+.2f}%|{before['interval_ms']['p95']:.3f}|{after['interval_ms']['p95']:.3f}|{p95_delta:+.2f}%|")
lines+=['','## 本轮三模式完整窗口','',
        '|模式／场景|FPS|P50／P95／P99帧ms|最大ms|>50ms帧|', '|---|---:|---:|---:|---:|']
for mode in ('deep','summary','off'):
    for name,key,session in scenes:
        if mode=='off':
            current=data['offWindows'][key];s=current['intervalMs'];fps=current['observedFps']
            import csv
            with (ROOT/'run-client/clientGameTest/benchmark/api-715-off-clean-20261105'/f'{key}.csv').open(encoding='utf-8-sig',newline='') as stream:
                stalls=sum(float(r['interval_ms'])>50 for r in csv.DictReader(stream))
        else:
            current=data['modes'][mode]['windows'][key];s=current['interval_ms'];fps=current['fps'];stalls=s['stalls']['50']
        lines.append(f"|{mode.upper()}／{name}|{fps:.2f}|{s['p50']:.3f}／{s['p95']:.3f}／{s['p99']:.3f}|{s['maximum']:.3f}|{stalls}|")
lines+=['','## 旧热点是否解决','',
        '以下保留同边界scope观测；不同sequence的最大值不能拼成一帧，API同步submit不包含更早的全部apply和所有defer等待。', '',
        '|移动热点|7.1.4 DEEP|7.1.5 DEEP|7.1.5 SUMMARY|', '|---|---:|---:|---:|']
before=old['sessions']['2'];de=data['modes']['deep']['sessions']['2'];su=data['modes']['summary']['sessions']['2']
for name in ('RESOURCE_RETIREMENT','ACCELERATION','UPLOAD','RESOURCE_INDEX','IMPORT','BUFFER_ALLOCATE','BLAS_ALLOCATE'):
    b=before['owner_scope_wall_ms'].get(name,{}).get('maximum')
    a=de['ownerStages'].get(name,{}).get('maximum');c=su['ownerStages'].get(name,{}).get('maximum')
    fmt=lambda v:'缺测' if v is None else f'{v:.4f}ms'
    lines.append(f'|{name} 最大|{fmt(b)}|{fmt(a)}|{fmt(c)}|')
for percentile in ('p50','p95','p99','maximum'):
    values=[s['by_kind_ms']['UPDATE'][percentile] if 'by_kind_ms' in s else s['submissions']['UPDATE'][percentile] for s in (before,de,su)]
    lines.append(f"|UPDATE {percentile}|"+'|'.join(f'{v:.4f}ms' for v in values)+'|')
lines+=['','## 光照GPU热点','',
        '同queue／native frame／sequence配对，去掉前6个sequence；按同帧区间总和算占比。NativeLightingFrameFull是光照区间，不冒称包含更早全部资源提交的完整请求GPU。SUMMARY无分层GPU样本，OFF不打开产品诊断；缺测不记作0。', '',
        '|DEEP场景|样本|dispatch占比|真实RR占比|光照GPU P50／P95ms|', '|---|---:|---:|---:|---:|']
clean_deep=json.loads((HERE/'clean-deep-analysis.json').read_text(encoding='utf-8-sig'))
for name,key,session in scenes:
    current=data['modes']['deep']['sessions'][session];g=clean_deep['sessions'][session]['gpu_scopes_after_sequence6_ms']['NativeLightingFrameFull'];share=current['gpuSharePercent']
    lines.append(f"|{name}|{current['pairedGpuSamples']}|{share['NativeLightingDispatch']:.2f}%|{share['NativeDiffuseGiDLSSRR']:.2f}%|{g['p50']:.6f}／{g['p95']:.6f}|")
lines+=['','## 记录与复核','',
        '- 三种模式各正式RT窗口的原始CSV和txt：`run-client/clientGameTest/benchmark/api-715-{deep-performance,summary,off}-clean-20261105`。',
        '- 原始录制、初始GPU、首次初始化、CPU/GPU/在途/压力和协议证据见 `rtxpt-715-audit-evidence/clean-{deep,summary}-analysis.json`；每个输入含SHA-256。',
        '- 汇总与逐request细分：`rtxpt-715-audit-evidence/clean-hotspot-comparison.json`。',
        '- 本表只比较已实测窗口。719／977／4096固定规模完整36窗、长期压力和真实前台全屏仍单列待验收。', '']
out=HERE.parent/'rtxpt-715-clean-performance.md'
out.write_text('\n'.join(lines),encoding='utf-8')
(HERE/'clean-gains.json').write_text(json.dumps(dict(comparison=comparison,reportSha256=hashlib.sha256(out.read_bytes()).hexdigest()),ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print(json.dumps(comparison,ensure_ascii=False))
