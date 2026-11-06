# 7.1.2 完整地形低 FPS 根因

日期：2026-11-04。本次只离线分析已经结束的完整地形录制，没有再启动客户端。结论：已找到两条足以解释主要卡顿的 **API 实时资源更新问题**。旧路线的 MC 原生底图＋低分辨率 RT 光照分工继续保留；当前低 FPS 不能归结为这条路线必然慢，也不能宣称高帧率已经实现。

## 1. 移动时的最大根因：局部 mesh 变化引爆全场景属性重提和二次方查找

源码链条：

1. `RtxptDelta.java:80` 将局部 mesh 变化汇总成 `mappingsChanged=true`。
2. `RtxptRenderer.java:594` 将这个布尔值交给 `prepareNativeLighting`。
3. `RtxptRenderer.java:241` 清空所有 native 属性，接着遍历全部 items，按三角角点重新分组 baseline／RGBA；使用 Float／Integer 装箱列表，再转成数组，逐材质组 JNI 重提。所有实例属性也被重提。
4. `rtxpt_jni.cpp:1306` 的 clear 设置 `metadataDirty=true`。
5. `rtxpt_jni.cpp:1249`、`:1293` 的 baseline／vertex-color 校验在 dirty 时分别遍历 **全部 mesh 的全部 geometry** 并拼名字；每个属性调用都这么做，找到后也没有终止遍历。全场景重提与逐项全场景校验叠加，出现 O(G²) 查找。
6. `rtxpt_native_lighting.h` 的 `UploadAttributes` 随后打包完整场景角点、重新创建并上传整套属性 buffer。

这不是仅凭源码推测。第二 session 排除首次初始化后的 28 次提交：墙钟合计 **42.578 s**，同一 owner 线程 CPU 合计 **38.875 s**；提交 P50 **1858.95 ms**、最大 **2423.43 ms**。其中未展开 SUBMIT self 合计 36.756 s。

已有 JFR 对这部分完成最后一层定位：第二 session 的已观测后续区间为 UTC `01:04:35.650884700`～`01:05:18.299161500`。2005 个 Render thread 样本中：

|调用|样本数|占采样数|
|---|---:|---:|
|`nativeLightingVertexColors`|796|39.70%|
|`nativeLightingBaseline`|791|39.45%|
|`resources`|161|8.03%|
|`frame`|74|3.69%|

两个属性 JNI 合计 **79.15%**，与源码中的二次方校验和反复字符串构造相符。JFR 是统计采样，不能将比例冒称精确函数计时，但已能确定主要函数和算法问题。

同一 session 从首次发布到 sequence 29 的 API 累计计数还显示：

- 实例属性准备访问从 977 增至 23,187；baseline／RGBA 各从 2,201,256 增至 52,154,964 个角点。
- 属性布局重建从 1 增至 22；属性上传累计从约 35.3 MB 增至 836.0 MB。
- API submit 的 Java 分配累计从 773,261,336 B 增至 6,345,591,768 B，即后续提交又分配约 **5.57 GB**。这是累计分配量，不是常驻内存。
- JFR 分配来源主要是 `prepareNativeLighting` 的 Float 装箱、ArrayList 扩容、Long／Integer 和数组；GC pause 约 61.8 ms，远不足以解释 42 秒卡顿。主要问题是重复计算和校验本身，不能简单归咎于 GC。

资源变更身份显示这里主要是地形 mesh 变更，并非某个复杂实体模型才能触发。普通流入和地形重编译必须高效支持，不能禁止更新来绕开。

## 2. 静止时的最大根因：动画纹理经过同步文件导出／导入资源路径

`RtxptDelta.prepare` 为资源变化创建 delta 目录，经 `RtxptScene.exportModel` 写 PNG／模型和 manifest；`RtxptRenderer.submit:559` 同步调用 native `resources`；`rtxpt_retained_scene.inl:96` 执行 HostImport，`:98` finalize textures，`:122` 无条件 `waitForIdle()`，随后拷贝纹理、同步材质及退休资源。

静止场景的正式 JFR 窗口由录制的 `BenchmarkWindow` 直接读取，UTC `01:03:53.470159800`～`01:04:01.600947100`，没有假设本机时区。388 个渲染线程样本中 **230 个（59.28%）在 `resources`**，73 个在两个属性 JNI。窗口内接受了 354 次单纹理 upsert、4 次 terrain mesh upsert，说明静止画面仍有真实纹理动画和少量地形变化。

对整个第一 session 初始化以后的提交分组（范围比正式 8 秒窗口更大）：

|提交类型|次数|合计|P50|P95|
|---|---:|---:|---:|---:|
|UPDATE|110|9753.71 ms|101.46 ms|178.97 ms|
|WAIT 类、无本轮资源更新|82|107.02 ms|1.20 ms|2.09 ms|

这些 WAIT 标签是 API 提交分类，不能理解为每帧都在等某一个 fence。它们仍然执行新光照帧。

可逐帧核对的证据：sequence 42 只有 8 张纹理更新，没有 mesh／材质／实例变化，submit 208.193 ms、RESOURCES 197.804 ms；sequence 99 只有 7 张纹理更新，submit 184.674 ms、RESOURCES 175.723 ms。两例已足以排除“必须大几何重建才慢”的解释。

110 次 RESOURCES inclusive 合计 6.375 s，owner 线程 CPU 约 1.422 s；存在明显墙钟等待，CPU 时间为 Windows 较粗粒度计数，短阶段 0 不能解释为没有 CPU 工作。**资源更新是静止阶段的大头，且明确发生在 API；未精确拆开的是资源内部每种等待占多少。** 现有逐帧 CSV 没有给出每次 device-idle、导入器内部等待和退休等子项，不能把 197.804 ms 全写成 `waitForIdle`。

修复方向已经明确：动态纹理和 mesh 用内存增量提交；资源更新不用无条件设备清空；安全地版本化和异步退休。内部等待的详细分解属于同批诊断补齐要求，不影响现在交接修复。

## 3. RR、GPU 和宿主路径的实际位置

第一 session 已完成 GPU scope 中，native lighting dispatch P50 约 3.675 ms、P95 5.487 ms；diffuse GI DLSS RR P50 约 2.361 ms、P95 2.711 ms。两者是实测 GPU 范围，可能受队列／调度影响，不能简单相加后保证某个 FPS。

RR 的成本确实存在，但不是上述 100～2400 ms 更新卡顿的首要解释。RR 保持默认开启。GPU 光照遍历仍有约 1.024M primary rays、1.82M bounce rays、137M source nodes 等工作量；修复更新瓶颈后，还需把实际 GPU 工作纳入 180 FPS 的 5.56 ms 预算，不能宣称只改 CPU 就保证 180 FPS。

宿主 GL 的 native copy、external copy、composite draw CPU P50 约 0.05／0.10／0.073 ms，并非主要百毫秒卡顿来源。API 当前真实执行半分辨率光照、GI RR，beauty frame=0；分辨率是底图 2560×1600、光照 1280×800，未误跑成全分辨率 beauty。

MC 侧也有重复稀疏源快照／map 分配，属于配套优化；本次分配采样与耗时排名不支持把它当秒级卡顿的主要责任方。诊断摘要中的 `costs-steady.md` 又混入大量原版帧，不能用它的全局均值代替本报告的分 session、分提交和精确 JFR 窗口结果。

## 4. 本次运行结果和边界

- RTX 5080 Laptop GPU，NVIDIA 616.92；开始前 3 个 GPU 基线均为 0%。VSync 关，MC 配置 260（无上限），有效 throttle=NONE。
- seed=20261025、放大化地形、视距 12；静止山谷 637 chunks、719 meshes、约 54.8 万三角形，视距缺失区块 0。
- 原版静止约 818 FPS；RT＋RR 正式样本 145 帧、约 7.968 s、**18.20 FPS**，P50 13.434 ms、P95 146.180 ms、P99 850.703 ms、最大 875.538 ms；ACTIVE=145、fallback=0、新帧=146、旧帧复用=0。
- 原版移动完成 300 ticks／236 格；RT 移动进入约 977 meshes／73.4 万三角形后 45 秒超时，未完成运动采样。不能把它当完整移动 FPS 结果。
- 样本开启 DEEP、隐藏窗口、使用避开本机 JVM 崩溃的特定 JVM 参数。以上 FPS 是该受控对照结果，不是普通前台游戏最终成绩；大卡顿和上述函数责任已足够确定。
- 山脊、后续尺寸切换、彩色光、实体视觉组未完成；后台尺寸验证不等于真实前台全屏验收。没有在本批次重复启动客户端。
- 已修复 MC 侧 GL 能力误判：3.3 context 有 DSA／copy-image ARB 能力时可用，不能仅凭 GL 4.5 版本号拒绝；真实客户端已进入 native lighting 和 RR。该源码修复不在此前旧最终包中，本轮未将旧包重称新最终包。
- 首次初始化约 30 秒，单独列出，不混入稳态根因统计。宿主诊断 dropped rows=1683；native 事件按 session／sequence／scope_id 去重，未完成事件不算完成样本。JFR 仍独立提供正式窗口的调用栈证据。

## 5. 交付与复核入口

- 唯一新需求：`validation/rtxpt-next-dynamic-resource-requirements.md`，R01～R10 全部覆盖。
- 结构化统计、计数首尾值和输入 SHA-256：`validation/rtxpt-712-audit-evidence/terrain-root-cause.json`。
- JFR 原始窗口和采样聚合：`validation/rtxpt-712-audit-evidence/terrain-jfr-analysis.txt`。
- 完整录制：`run-client/clientGameTest/diagnostics/render-cost/20261104-090232/`；有效客户端日志：`build/api-712-audit/terrain/terrain-attempt4-client.log`。

API 仓库始终只读。本次不再跑相同二进制，后续按完整需求修复后再安排一次包含全部组合的验收。
