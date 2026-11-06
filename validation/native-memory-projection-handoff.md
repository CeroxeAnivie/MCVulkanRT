# 原生内存与精确投影合并修复

用户要求本批合并修复，目标为任务进程树提交峰值≤5 GB、移动180 FPS；不可关掉场景语义、复用旧帧或降硬内存限制冒充优化。API生产源码仍由原API子代理独占修改，主代理只读。不要完整重跑已有通过矩阵、重复发布或重做无关身份核验。

## 资源与证据

- MC：`<local-root>\code\MCVulkanRT`，当前依赖7.2.0-rc.9。
- API：`<local-root>\code\APIs\RTRendererAPI`。
- 内存场：`build/renderer-audit/direct-memory-profile`，已退出PID19332；已有VMMap XML、NMT、heap_info、逐进程CSV、JFR、两池CSV，不要复用旧PID。
- 工具：`D:\VMMap\vmmap64.exe`；所有重任务必须通过MC的`tools/Invoke-BoundedBuild.ps1`，总体≤10 GiB，Gradle --no-daemon。
- 当前用户看到的亮窗已失败自动退出：`build/renderer-audit/direct-manual-acceptance/run.log:374`。不要重开本批修前客户端。

## 完整问题与责任

1. 内存：进程树提交峰值8.264 GB。VMMap顶层Private Data 4,729,282,560 B、Heap 740,630,528 B；Java堆committed 2,080,374,784 B已匹配地址。剩余Private Data+Heap 3,389,538,304 B含JVM非堆，不能全部叫API或驱动。NMT总committed 2,839,572,480 B（与VMMap采样非原子，不能硬减作精确未知字节）。两上传池记录量远小于GB。须从已有资源计数/源码/明确分配大小给出保留容量归属；没有栈证据的归属明确待证，禁止猜测。优先定位GB大头，再修改已证明的生命周期或过量容量。若现有数据不足，交付一次定向隐藏运行所需的最小原生分配归属计数/抓取配置，不再做整场纯重复采样。API仅承担通用资源，不接管MC逻辑。
2. 精确投影：亮窗生存移动触发 `IllegalArgumentException: Native lighting currently requires a perspective exact projection`，抛出点 `RtxptNativeLightingParameters.pack:12`，经submitFrame→trySubmit→TerrainRenderer.submitCurrent导致永久回退。8820/8838帧fallback，该场582.30 FPS无效。隐藏spectator路线未覆盖生存视角变换。评估MC行走晃动/受伤等进入exact projection的合法变换，修正通用API投影契约与实际ray重建；不得仅绕过校验却产生错误光线。MC采集责任由主代理处理，需要MC配合时给出准确字段要求。
3. FPS慢树：rc8 seq8297与8330的SPARSE_REGIONS、QUERY_PREPARATION、UPLOAD已给出，查询是否嵌套必须按parent_scope_id核验，不能重复累加占比。当前优先内存和故障，避免扩大无证据重构。

## 交付与验收

- 尽快先报已确认的分配归属、字节上界、源码位置与未知项，再完成确证修复，不等文档收尾才回复。
- 单批交付所有API修改和必要诊断接线，MC主代理集成后仅运行一次相关隐藏验收（生存移动、静止、尺寸路径及峰值）；通过后才再给用户亮窗操控。收益表立即输出FPS、优化项、阶段平均/P95，退化照报，初始GPU>10%不归因绝对FPS。
- 投影专项覆盖原标准透视与合法晃动变换，检查重建光线和fallback=0；内存专项验证资源/在途fence生命周期，不靠清空在用资源压数值。
- 网络仅用会话指定的本机代理，进程设置不写项目；UTF-8。禁止push、部署、覆盖玩家配置存档。
