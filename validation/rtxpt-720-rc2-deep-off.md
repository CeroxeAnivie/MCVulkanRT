# 7.2.0-rc.2：一轮 DEEP、一轮 OFF 与剩余代码根因

结论：GPU 光源遍历的旧大头确实下降，谷地和山脊帧率提高；移动却被新区域索引的整池重包、整池上传拖慢。这版不能算移动性能验收通过。用户已要求立即修复，修复由原 API 子代理继续负责。

## 帧率和卡顿

| 场景 | 7.1.7 DEEP FPS | rc.2 DEEP FPS | 同模式变化 | rc.2 OFF FPS | OFF 相对 rc.2 DEEP |
|---|---:|---:|---:|---:|---:|
| 谷地 | 109.52 | 116.98 | +6.80% | 121.30 | +3.70% |
| 236 格移动 | 95.51 | 87.80 | -8.07% | 94.82 | +8.00% |
| 山脊 | 115.63 | 128.97 | +11.54% | 129.30 | +0.25% |

OFF 指关闭诊断，RT、GI 和 RR 仍开启。缺少 7.1.7 OFF 基线，不能把 OFF 对旧 DEEP 的差异全算成修复收益。旧版是历史同入口、同路线数据，没有做同期 ABBA，地形捕获和动态内容也存在少量差异。

| 移动帧时间 | 7.1.7 DEEP | rc.2 DEEP | rc.2 OFF |
|---|---:|---:|---:|
| P50 ms | 10.198 | 9.492 | 9.844 |
| P95 ms | 18.737 | 28.526 | 23.993 |
| P99 ms | 28.236 | 38.092 | 34.323 |
| 最大 ms | 45.148 | 56.172 | 100.603 |
| 超过 33.333333ms 帧数 | 4 | 29 | 17 |
| 超过 50ms 帧数 | 0 | 3 | 2 |

卡顿次数沿用 FrameProbe 的精确阈值，日志中的 `>33ms` 实际是 `>33.333333ms`。

## GPU 改善与 API 退化同时存在

以下是移动所属 session 2 的 GPU 区间统计，包含该会话启动后的预热和测量；排除 sequence≤6。它不是仅 15 秒性能窗的逐帧重放。嵌套区间不能相加。

| 区间或请求 | 7.1.7 | rc.2 | 含义 |
|---|---:|---:|---|
| GPU 光照派发平均 ms | 3.9314 | 2.1946 | -44.18%，旧遍历大头得到实质改善 |
| 完整 GPU 光照区间平均 ms | 7.2714 | 6.0602 | -16.66%，包含派发、RR、复制和区间内调度间隙 |
| 真实 RR 平均 ms | 2.6911 | 2.7407 | 无实质改善，约占新完整区间 45.2% |
| GPU 上传平均 ms | 0.00530 | 0.06630 | 新区域池全传放大上传成本 |
| API UPDATE 请求平均 ms | 4.3974 | 9.1508 | 变更请求变慢 |
| API UPDATE 请求 P95 ms | 9.6862 | 20.5475 | 卡顿关键退化 |
| API UPDATE 请求最大 ms | 27.5918 | 41.0066 | 新峰值仍在 |

光源统计按两次 session 2 的全部 88 个有效轮询样本计算：平均 source nodes 从 76.267M 降到 4.524M，约 -94.07%；receivers 895,937→895,985，sources 23,721.94→23,738.75，shadow rays 906,119→892,949，bounce rays 1.791875M→1.791971M。工作量相近，没有通过降分辨率、关 GI/RR 或复用旧帧换收益。轮询均值不是性能窗逐帧加权均值。

## 剩余热点与代码根因

| 优先级 / 热点 | 实测证据 | 代码根因 | 责任与修复方向 |
|---|---|---|---|
| 首要：局部光源变化触发全区域重包 | 保留的 307 个 SPARSE_REGIONS 作用域平均 2.846ms、P95 7.114ms、最大 8.529ms | `renderer-rtxpt/src/main/cpp/rtxpt_sparse_regions.h:63` 全 frontier 扫描和排序、逐 root 比较；`:94` 整个 packed 清零重建；`:100` 遍历所有 cell 并重排所有列表。一处 coverage 变化也重包整池 | API：增量维护受影响 roots/cells，稳定槽位，局部修改 packed |
| 同一链条：区域池整块上传 | session 2 共 385 次 build，区域池 5.70→10.25MB，累计区域上传 4,000,184,128 字节 | `rtxpt_sparse_lighting.h:169` 在 regions.dirty 时一次 writeBuffer 整个 packed；新的 mesh mapped arena 未覆盖这条路径。NVRHI `d3d12-buffer.cpp:582/599/622` 仍执行 suballocate、memcpy、CopyBufferRegion | API：只上传真正变化区间，保留 buffer/fence 生命周期；不能只把全量复制搬到 worker |
| 常态 GPU：真实 RR | 平均 2.741ms，P95 3.068ms | `rtxpt_native_lighting.h:702` 调用 RR，`rtxpt_native_rr.h:151/160` 计时并执行 slEvaluateFeature；每个真实新帧都评估 RR | API 接线 / NVIDIA 执行边界；内部网络未展开，没有证据称内部存在 bug |
| 常态 GPU：剩余光照与真实射线 | 派发平均 2.195ms、P95 3.627ms；约 102.4 万 primary、179.2 万 bounce、89.3 万 shadow / 轮询样本 | `rtxpt_native_lighting.h:647/695` fused dispatch；`RtrNativeLighting.hlsl:225/240` 几何及遮挡 RayQuery，`:508` 稀疏源求光 | API；仍有真实采样/遮挡工作，当前 fused 统计不能独立分摊每条射线耗时 |
| 次要：SDK 拓扑准备 | 保留 136 个 PREPARATION 作用域平均约 0.315ms、P95 1.785ms、最大 2.991ms | SDK Scene.cpp HostRefreshTopology 在增长、skinning、targets、epoch 等条件回退 RefreshBuffers；本版 journal 已减少常规全表准备 | API；存在剩余回退，但证据不支持继续把它列为新退化第一原因 |
| MC 次要开销 | update 分类中 BLOCK_LIGHTS 平均 self 0.415ms、ATLAS 0.317ms、DYNAMIC_LIGHTS 0.100ms；分类覆盖多个视点，不等于移动 15 秒窗 | MC 真实场景采集、光源及纹理同步；最大 ADMISSION 等待来自同步调用 API，并非 MC 又计算了一遍区域索引 | 本次新增区域索引退化由 API 修；MC 不能靠不报真实变化解决 |

SPARSE_REGIONS/PREPARATION 作用域因 CSV 轮转只保留部分会话，不能用其总时长冒充完整移动窗分解。区域上传 4.000GB 是整个 session 2（含启动、预热和移动）的累计，不是严格 15 秒窗总量。作用域 wall 包含等待/调度；thread CPU 的量化值不足以称为精确独占 CPU 时间。

区域索引也不是每一帧无条件重建。`RtxptRenderer.java:624` 仅在 rebuild 或 pendingSparseIds 实际内容变化时提交，`rtxpt_sparse_lighting.h:156` 在 headerDirty=false 时返回。问题是动态场景的真实局部变化仍放大成整池工作。

旧 RC1 的 43 个粗 global roots 已修：本轮所有空间轮询样本 global resident / visited 均为 0。正确策略是粗根无法区域化时继续拆子节点，保留真正不可区域化单叶的保守 fallback，不漏光源。这个问题与当前全池重包是两条不同机制。

## 本轮条件与身份

- 2026-11-06 本机时间，DEEP `matched-deep-b1`，OFF `matched-off-b1`，均完整 `MCVULKANRT_COMPLEX_BENCHMARK_OK` 和 `BUILD SUCCESSFUL`，exit 0。
- 初始 GPU 三样本峰值：DEEP 3%、OFF 0%；旧 DEEP 2%。
- 原版无上限 260、VSync=false、采样期间 throttle=NONE；从创建起隐藏窗口，没有抢焦点。后台 2560×1600，非真实前台全屏。
- MC 清晰底图 + 1280×800 双 HDR、真实一跳 GI、DLSS_RR；reuse=0、waiting/fallback/unexpectedFrames=0。
- 两次 CICompilerCount=2；同一 MC 源码与四模块候选坐标。MC 默认依赖仍为 7.1.7，测试用参数选择候选。
- 总任务 Job 10GB，子树 cap 9.5GB、host reserve 0.5GB；DEEP 子树峰 8.396GB、OFF 8.318GB，均完成退出。此前 RC1 在更低 7.5GB 子树 cap 下失败，不能据此认定泄漏。
- DEEP 诊断队列最终 depth=0，四类 dropped=0、high-water=27/256；OFF 没有诊断 CSV/JFR 输出。
- 版本 `top.ceroxe.rt:{renderer-api,renderer-core,renderer-nvidia,renderer-rtxpt}:7.2.0-rc.2`，候选状态，未发布正式 7.2.0、未上传 GitHub 二进制。
- renderer-rtxpt JAR SHA256 `63e5e49be8011dd66852c69922bc6b19ba3ed6d04e8d4eaf8b782b40c9b03ca8`。
- runtime ZIP SHA256 `aa0596117d8225d4b5bb8307e645d5c0de0c351b726c1338b0ffa3ff1f930b66`。
- 实际加载 DLL SHA256 `b6125553e89c026094855955eceef65ed64c1f972d3a70d2d461f1424b0d3f8f`，与 Maven/strict runtime 一致。
- shader ABI `a55baefd8fa75d764352d32a47475172a1db26b936b5cd8ba7faefdd2afc2dae`；1866 个外部依赖保持锁定，7.1.7 基线未改变。

## 原始证据

- `build/renderer-audit/7.2.0-rc.2/matched-deep-b1/` 与 `matched-off-b1/`：run.json、初始 GPU、日志、诊断。
- `run-client/clientGameTest/benchmark/api-7.2.0-rc.2-matched-deep-b1/` 与 `api-7.2.0-rc.2-matched-off-b1/`：六个性能窗原始 CSV/TXT。
- `validation/rtxpt-720-evidence/rc2-matched-b1-final-pair.json`：三组性能窗、GPU/空间轮询、输入 SHA256。
- `validation/rtxpt-720-evidence/rc2-matched-deep-b1-analysis.json`：API 请求、部分 native CPU、GPU、MC 分类耗时。
- API `build/reports/resource-root-followup/rc2-package/receipt.json`：四模块/runtime/DLL/依赖与旧基线身份。

本文件为新验收记录，没有向历史报告或旧交接追加内容。
