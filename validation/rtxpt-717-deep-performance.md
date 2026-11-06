# 7.1.7 DEEP 实测：资源尖峰改善，平均帧率未获实质收益

2026-11-05。正式新样本为 `build/renderer-audit/7.1.7/clean-deep-matched-a2`，游戏验收及 Gradle 实际退出成功。对照复用 7.1.6 的 `deep-idle-retry-20261105` 已完成性能窗口，不重跑旧版。旧进程后来在额外验收阶段发生 JVM 崩溃，不能写成整个旧进程通过。

两边均采用原生窗口→RT窗口、原生移动→回到起点→RT移动的相同顺序，2560×1600、1280×800 双 HDR、GI2、真实 DLSS RR、无介质、无 signal reuse、无 VSync、260 无上限、throttle=NONE，窗口隐藏。初始 GPU 峰值旧0%、新2%。本次新进程 CICompilerCount=2，旧进程为默认；同入口默认编译线程的首次新进程发生 JVM native crash，原始日志及 hs_err_pid14636 保留。历史先后测量，没有同期 ABBA，少量场景三角形和加载批次差异保留，不将小幅差异归因到单处代码。

## 量化结果

|指标|7.1.6|7.1.7|变化|
|---|---:|---:|---:|
|谷地 FPS|112.39|109.52|-2.55%|
|236格移动 FPS|95.38|95.51|+0.13%|
|山脊 FPS|121.79|115.63|-5.06%|
|移动帧 P95 / ms|19.933|18.737|-6.00%|
|移动帧 P99 / ms|28.315|28.236|-0.28%|
|移动最大帧 / ms|51.353|45.148|-12.08%|
|移动 >50ms 帧|1|0|少1帧|
|移动 >33ms 帧|2|4|多2帧|
|移动 API UPDATE P95 / ms|12.0492|9.6862|-19.61%|
|移动 API UPDATE P99 / ms|15.8964|13.0121|-18.14%|
|移动 API UPDATE 最大 / ms|43.9258|27.5918|-37.19%|
|移动 API UPDATE 平均 / ms|5.0016|4.3974|-12.08%|
|删除146项的请求 / ms|43.9258|8.6523|-80.30%|
|移动完整GPU光照 P95 / ms|10.2337|9.3738|-8.40%，仍高于4ms|

API移动会话常规提交2110→2126、UPDATE615→605，必须结合工作量看；上述两笔146项请求是同类操作，不是同一帧的重放。旧请求还更新1张纹理，新请求没有纹理更新。最大值不能代表常态收益。

## 根因与责任

|问题|实际证据|代码及判断|责任|
|---|---|---|---|
|拓扑变化重复创建TLAS，mesh积压挡住TLAS回池|移动TLAS分配238→7；9笔纯删除中的分配9→0；146项删除时分配7.9472ms→0|`rtxpt_retained_scene.inl:303` 容量预留与 `:478` 独立双fence回收；这一旧病已实测压下|API，已修有效|
|SDK辅助表随精确尺寸重建|SDK_TLAS_UPLOAD P95 1.0909→0.5509ms，最大20.1147→1.0226ms|`tools/patches/rtxpt-tlas-capacity.patch` 保留容量和CPU scratch；仍需写入实际TLAS数据|API，明显改善|
|拓扑准备仍做完整SDK Refresh及dense数据维护|PREPARATION P95 1.9919→1.9870ms，基本未变；146项删除仍有RESOURCE_INDEX 2.6138ms|`rtxpt_retained_scene.inl:733` 仍调用 `m_scene->Refresh`；`:741` 遍历dense mesh库存；`rtxpt_native_lighting.h:397` 属性变化处理仍有工作。合并上传没有消除所有准备工作|API，未解决|
|每帧真实RT/GI和RR成本仍在|移动GPU完整链P95 9.3738ms；光照dispatch P95 5.7934ms；RR P95 2.9475ms，嵌套范围不能相加|`rtxpt_native_lighting.h:623`；shader `RtrNativeLighting.hlsl:523` 一跳GI及 `:560` 主入口；`rtxpt_native_rr.h:136` 调用 slEvaluateFeature。当前证据到执行段，尚未证明shader内具体分支或RR网络内部哪一步最慢|API/SDK，主要常态耗时仍在|
|新样本最慢API UPDATE落在mesh上传|sequence37 / revision16，总27.5918ms；其中BUFFER_UPLOAD 14.4707ms，2次写、1,019,760B|`rtxpt_memory_resources.inl:259` 的两次writeBuffer。内部上传块申请、复制或驱动等待尚未独立区分，不能冒称已找到更深根因|API/NVRHI，剩余峰值待展开|

静态FPS下降已如实保留；这轮还没有证明下降具体由哪段代码造成。不能用资源分配减少代签静态FPS改善，也不能把一笔43.9ms更新的优化幅度套到每帧。

## 验收和证据

正式新样本三窗口均无fallback、waiting、unexpected或旧信号复用；完整地形和236格移动通过，诊断队列四类丢失均0、队列最终清空、协议fault0。Flight观察missed旧688、新1065，非零须保留；不能宣称所有native事件完整。JVM崩溃补测、首轮入口不一致的RT-only样本都保留，后者不用于正式收益表。

- 新原始日志：`build/renderer-audit/7.1.7/clean-deep-matched-a2/run.log`。
- 新性能窗口：`run-client/clientGameTest/benchmark/api-7.1.7-clean-deep-matched-a2`。
- 旧新完整统计及原始输入哈希：`rtxpt-717-evidence/baseline-716-analysis.json`、`rtxpt-717-evidence/candidate-717-analysis.json`。
- 统一分析脚本：`rtxpt-717-evidence/analyze_recording.py`。
- 7.1.7源码提交 `fc72bb486399a310bd5aba86f175134938f02974`；DLL SHA256 `e19ef2868f6c26b32946fcb8caf8102b52fbeadab455cc7054833a684248d35d`，已核对的runtime ZIP `8daf78b2814e167e9d2848e38b4dfd5c0c7902c68f1ba678d1f6d70ad319cf18`；运行日志实际加载该runtime目录，并打开7.1.7。

本轮仅切MC依赖至7.1.7并做DEEP性能验收；没有再做SUMMARY/OFF、完整验收矩阵或最终打包，也未部署启动器。
