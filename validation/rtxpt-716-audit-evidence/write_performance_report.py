"""Render completed acceptance results; no mutation of historical reports."""
import json
from pathlib import Path

HERE=Path(__file__).resolve().parent
ROOT=HERE.parent.parent
r=json.loads((HERE/'results.json').read_text(encoding='utf-8'))
scenes=[('谷地','valley-2560x1600-rt'),('移动236格','dynamic-motion-rt'),('山脊','ridge-2560x1600-rt')]
lines=['# 7.1.6 MC 实测与旧热点复核','',
'2026-11-05。对照为最终 MC 修复版7.1.5，不是更早缺 normal／诊断唤醒的版本。历史先后测量，没有同期 ABBA；SUMMARY 的7.1.5对照用 CICompilerCount=2，新轮 JVM 参数在原始日志和 results.json 中保留。整包同时更新 RTXPT DLL 与 NRD.dll，收益不能全部归给某一处代码。','',
'固定路线：MC底图＋1280×800双HDR光照＋稀疏源＋确定性一跳GI＋真实GI RR＋GPU合成；宿主2560×1600，GI2／距离6／强度0.35，介质／FG关闭。260无上限、VSync关闭、throttle=NONE。测试窗口始终隐藏，未切用户真实全屏。','',
'## 初始条件与实际收益','',
'|模式|初始GPU峰值|绝对FPS对照条件|','|---|---:|---|']
for mode,d in r['modes'].items():
    lines.append(f"|{mode.upper()}|{d['baseline']['peak_initial_gpu_percent']:.0f}%|{'具备；历史对照' if d['absolute_fps_comparison_eligible'] else '不具备；仅热点分析'}|")
lines += ['', '|模式／场景|7.1.5 FPS|7.1.6 FPS|变化|帧P95旧→新 ms|>50ms帧旧→新|', '|---|---:|---:|---:|---:|---:|']
base=json.loads((HERE.parent/'rtxpt-715-mc-side-evidence/results.json').read_text(encoding='utf-8'))
for mode,d in r['modes'].items():
    for name,key in scenes:
        w=d['windows'][key];b=base['modes'][mode]['windows'][key]
        if d['absolute_fps_comparison_eligible']:
            lines.append(f"|{mode.upper()}／{name}|{w['baseline715_fps']:.2f}|{w['fps']:.2f}|{w['fps_change_percent']:+.2f}%|{w['baseline715_p95']:.3f}→{w['p95']:.3f}|{b['over50']}→{w['over50']}|")
        else:lines.append(f'|{mode.upper()}／{name}|—|—|受干扰，不计算|—|—|')
lines += ['', '所有窗口的 P50／P95／P99／最大、卡顿计数、场景规模、有效限速和逐帧原始输入哈希均见 `rtxpt-716-audit-evidence/results.json`。首帧和冷初始化没有混进稳态窗口，另在完整ADMISSION与失败记录保留；完整请求不只看某次成功trySubmit。','',
'## 移动热点','',
'下面为API渲染线程独占耗时占比，避免相加嵌套inclusive。它不是整个MC整帧占比。','',
'|模式|独占热点排名／占比|','|---|---|']
for mode in ('deep','summary'):
    if mode not in r['modes']:continue
    d=r['modes'][mode]
    lines.append('|'+mode.upper()+'|'+'；'.join(f'{name} {pct:.1f}%' for name,pct in d['mobile_owner_exclusive_share_percent'][:8])+'|')
lines += ['', '|模式|API UPDATE P95／最大 ms|IMPORT P95 ms|PLACED_BIND P95 ms|PREBUILD P95 ms|同步退休最大 ms|', '|---|---:|---:|---:|---:|---:|']
def metric(d,stage,key='p95'):
    return d['mobile']['owner_scope_wall_ms'].get(stage,{}).get(key)
def fmt(value):return '无样本' if value is None else f'{value:.4f}'
for mode in ('deep','summary'):
    if mode not in r['modes']:continue
    d=r['modes'][mode]
    if not d['absolute_fps_comparison_eligible']:continue
    u=d['mobile']['by_kind_ms'].get('UPDATE',{})
    lines.append(f"|{mode.upper()}|{fmt(u.get('p95'))}／{fmt(u.get('maximum'))}|{fmt(metric(d,'IMPORT'))}|{fmt(metric(d,'PLACED_BIND'))}|{fmt(metric(d,'RESOURCE_PREBUILD'))}|{fmt(metric(d,'RESOURCE_RETIREMENT','maximum'))}|")
lines += ['', '后台HEAP_ALLOCATE与渲染线程的virtual object／prebuild／placed bind分别保留。CPU热路径committed分配的旧代码已替换，不等于所有分配成本为零；arena不足时的全部defer仍计入MC ADMISSION，初始化也保留独立证据。资源回收用cursor继续处理第9项以后；metadata按变更journal更新，首次建表和真实dense迁移不伪装为零工作。','',
'## 实际池状态、完整性和诊断','',
'|模式|移动末次heap／leased MiB|预约／defer／容量拒绝|buffer／BLAS池命中|淘汰／回收尝试|', '|---|---:|---:|---:|---:|']
for mode in ('deep','summary'):
    if mode not in r['modes']:continue
    d=r['modes'][mode];a=d['arena_snapshots'].get('last',{})
    if a:
        lines.append(f"|{mode.upper()}|{int(a['heap_bytes'])/1048576:.1f}／{int(a['leased_bytes'])/1048576:.1f}|{a['reservations']}／{a['deferrals']}／{a['capacity_rejections']}|{a['buffer_pool_hits']}／{a['blas_pool_hits']}|{a['evictions']}／{a['recycle_attempts']}|")
lines += ['', 'heap／lease是分配器容量，不能当作物理VRAM。完整队列丢行／observer missed／协议记录与raw CSV在结果JSON和deep／summary-analysis.json中；最后池快照不能代替长期压力验收。','',
'## 首帧超时与验收范围','',
'首场GPU100%的完整验收在首帧失败。根因已到MC代码：首次同步设备初始化3.524s，首次trySubmit 3.661s，却在调用前启动2s等待deadline；第一次返回defer就立即超时。现改为首次真实defer后启动2s准入等待，接受后单列2s输出等待，没有调大上限。失败原始证据保留在first-admission-failure.json，空闲重试的完整日志与功能标记在results.json。','',
'CPU测试 '+str(r['tests'])+'。严格预编译、禁signal reuse，离屏12个fresh输出通过；完整游戏、三模式和最终打包分别以各自日志为证，不能用一个通过替代另一个。API发布方随后已补齐最终DLL的36格，但GPU4ms预算0格通过、CPU预算0/18通过；长期压力和真实前台全屏仍未全部验收。','',
'最终MC包 SHA256 `'+r['package']['packageSha256']+'`。未部署启动器、未覆盖玩家配置或存档。审查与代码依据见[7.1.6审核](rtxpt-716-audit.md)。','']
if r['pending_modes']:
    lines += ['## 未完成项','', 'SUMMARY／OFF尚未取得正式性能窗口，不能借用7.1.5或API夹具代签。DEEP的地形／移动／山脊、尺寸往返和运行时OFF已通过；后续彩灯阶段Graal jvmcicompiler.dll崩溃，整个DEEP进程未通过。已保留18张截图及崩溃记录，编译线程调整补测尚被NVIDIA查询阻塞，原因不冒称已证实为API或驱动内部缺陷。','']
(ROOT/'validation/rtxpt-716-performance.md').write_text('\n'.join(lines),encoding='utf-8')
