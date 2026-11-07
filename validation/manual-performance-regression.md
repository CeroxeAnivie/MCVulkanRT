# 本轮人工运行 FPS 退化：代码对应根因

## 结论与测量口径

运行 manual-retained-update-memory，API 7.3.1，初始 GPU 0%，正常地形、创造、指令、视距 16、VSync 关闭、限速 260。用户在本次运行中把 1600×1000 改为 2560×1494；纯手动路径，没有同条件受控 A/B。客户端 PID 15256 已正常退出，BUILD SUCCESSFUL；本次一次启动授权已消耗，不重开客户端，不使用 CU。

排除 VMMap/NMT 抓取区间及两侧各 1 秒后，区块灯光队列已空的人工移动窗口 433 帧，24.05945 FPS，帧间隔均值 41.5637 ms/P95 75.0119 ms。区块队列已空不等于地形与实体不再变化。

渲染线程 API_JOIN 均值 31.4349 ms/P95 59.3989 ms，占平均帧间隔约 75.6%。API owner 墙钟均值 31.6072 ms，线程 CPU 均值 24.6464 ms（Windows CPU 时间有 15.625 ms 量化）。GPU 光照 dispatch 均值 1.23226 ms/P95 4.10090 ms；不能把 31 ms 主等待解释成纯光照 shader 慢。GPU NativeLightingFrameFull 均值 9.59817 ms/P95 18.86541 ms，不能和包含/重叠阶段相加。

## 一、7.3.1 新增的全局区域核对

- 文件：<local-root>/code/APIs/RTRendererAPI/renderer-rtxpt/src/main/cpp/rtxpt_sparse_regions.h。
- Update 第 319 行：`if(rebuilding||topologyChanged)ReconcileFrontier(tree,nodes,changed);`。任意拓扑变化进入全局核对，不仅首次构建。
- ReconcileFrontier 第 174–177 行从 tree.root 找出全部最终 frontier；第 181 行扫描全部旧 roots；第 182 行清写整个 owners；第 183–187 行遍历全部最终 roots、MatchMembers，并调用 UpdateRoot。相比原来受影响子树的 Sync，这把局部拓扑更新扩大成全局检查。并非每帧无条件全量重建，bounds-only 路径仍存在。
- PublishCell 第 263 行新增 `publishRoots.assign(...)` 后排序，增加了每次发布的复制工作。
- 同夹具发布前微基准 regions 均值 3.796080→4.686610 ms（+23.46%），P95 4.6323→7.3488 ms（+58.64%）。这是已测出的新退化，不能被 prepare 改善掩盖。
- 本轮 seq429/rev156 的 regions 93.1199 ms，self 73.4669 ms，线程 CPU 78.125 ms，说明该阶段有真实 CPU 长尾；它不是全部稳定帧的平均。
- 修复方向：先确定同一事务最终 owner/frontier，再只处理受影响根与成员；保留防止旋转/删插漏源的正确性，不能直接删掉 reconcile 或回退到已知漏灯路径。

## 二、BLAS 生命周期与回收池不匹配

- rtxpt_memory_resources.inl 第 162–166 行：每个新导出 mesh 从 spareMeshBlases 逐项找 CompatibleBlas；未命中就 createAccelStruct。
- rtxpt_retained_scene.inl 第 830–849、861–864 行：可 refit 时仍先准备另一个目标，再把 source clone 到目标后 refit；旧 source 随上一 GPU generation 退休，不能提前破坏仍在用的对象。
- 同文件第 469–476 行：BLAS spare 池仅 64 项/64 MiB；第 517–521 行：一个退休 generation 每次只回收最多 8 个 mesh，未完成留待后续观察。
- 原生日志实际新建 Retained mutable BLAS 121834 次，池命中 29992 次，两者合计恰为 exported_mesh_variants 151826；80.25% 变体重新创建目标 AS。1847 次 preparation，平均每批约 82.2 个变体，池淘汰 118283 次。池与安全退休速度跟不上此工作量，形成对象/驱动资源创建销毁抖动。
- 这条生命周期在 7.3.0→7.3.1 未修改，是持续热点，不能冒称全部新退化由 7.3.1 引入。累计 BLAS 分配 8.155 GB 是周转量，不是驻留内存。
- 修复方向：以 fence 完成和稳定资源身份维护可复用目标，按实际批量与字节预算设计回收/池；避免 refit 每次重新创建目标对象，保留旧 generation 的使用期。不能只盲目扩大内存池。

## 三、本轮内存深诊断叠加在资源创建热路径上

- rtxpt_memory_diagnostics.h 第 84–98 行 Created：第 87 行持有全局 mutex，第 90 行 GetResourceAllocationInfo、第 92 行 GetHeapProperties、第 94 行字符串/map、第 95 行格式化/入队；大于等于 4 MiB 再抓栈。Released 同锁擦表并入队。
- 本轮 137161 create + 137161 release = 274322 个资源事件，最忙 1 秒 4496 次 create；大资源抓栈共 97 次。这些工作由高频资源生命周期放大。
- Write 使用有界异步队列，实际 fputs 在独立 writer，不是同步磁盘写；进程级 GetProcessMemoryInfo 的 Scope 只有 13 次，不是每帧调用。事件锁的计时也不能冒充这把 memory census 锁的计时。
- 此项确有额外查询、锁和分配工作，但本轮没有关闭诊断的同条件 A/B，不能虚构它单独造成了多少 FPS 损失。
- 修复方向：资源类型/大小/heap 信息优先复用创建时已经知道的数据，移除重复驱动查询；详细 census 可关闭、分级或触发式采集，热路径只保留有界事件。

## 四、主线程为何直接掉帧

TerrainRenderer.java 第 275 行 `LightingOwner.await(pending.submission())` 在 API_JOIN 中等待当前帧结果。上面的资源准备、区域更新与执行都要先结束；等待因此直接进入帧时间。不能通过省略当前帧更新、缓存旧帧或缺场景贡献来伪造优化。

FeatureScene.java 的顶点比较与 mesh upsert 是潜在上游工作量入口，但尚未证明所有变体来自 part 顺序抖动；本报告不把未证实假说写成根因。

## 延迟证据的边界

- 1992 次 UPDATE 去重统计：平均 22.2262/P50 19.4276/P95 44.4835/P99 59.2952/max 456.6045 ms。与所选 433 帧 API_JOIN 不是同一统计总体。INITIAL 6179.5173 ms 单列。
- seq459/rev186 的 regions 435.6753 ms/self 434.8884 ms，但整条事务线程 CPU 为 0；需对齐采集暂停，不能把这个 wall 长尾当算法 CPU。
- seq429 upload 41.0234 ms，其中 1 MiB STAGING_ALLOCATE 18.1136 ms，线程 CPU 为 0，不能说成 18 ms 内存复制；Map 最大只有 0.0557 ms。
- seq826/rev553 TRANSLATION 100.0639 ms（Java 该字段未采 CPU），resources 18.8509 ms，native FRAME 17.349 ms，仍需展开；不能把全部提交归给一个阶段。
- rolling/慢组留存不全：slow_triggers 16197、missed_slow_groups 15291。三个重点事务所留 scope 与 complete 慢组 expected 数完全一致，其余保留样本不能冒充全程分布。
- 本轮 ETW VirtualAllocation 被 0x80070005 拒绝，无 ETW 数据。

## 原始证据

- build/renderer-audit/manual-retained-update-memory/manual-crash-analysis.json
- build/renderer-audit/manual-retained-update-memory/diagnostics/frames.csv、cpu-stages.csv、gpu-stages.csv、rtxpt-submits.csv、rtxpt-submit-stages.csv
- 同目录 rtxpt-flight-slow-cpu.csv*、rtxpt-flight-slow-groups.csv、rtxpt-arena.csv、scene-updates.csv、render-cost.jfr
- build/renderer-audit/manual-retained-update-memory-native.log

当前确认的是具体退化机制和真实热点，不是已完成修复。没有本轮修后 FPS，也没有 180 FPS 达标结论。

## 三组结果表（本轮修复前）

### 1. FPS

7.2.3 历史人工移动与本轮路线、分辨率过程、诊断模式不同，数字差仅描述历史差异，不是受控 A/B 收益。暂停菜单不当作静止场景。

|场景|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|正常静止（非暂停）|无匹配窗口|无匹配窗口|—|—|
|人工移动；本轮取灯光区块队列已空|46.7446 FPS|24.0594 FPS|-22.6852 FPS|-48.53%|
|本轮区块灯光仍在更新的人工移动|未采/无同口径|31.1395 FPS|—|—|

### 2. 同夹具 API 定向优化项

本表是发布前 CPU 微基准，不是 MC FPS；regions 的退化如实保留。

|项目|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|tree均值|0.9966 ms|1.1908 ms|+0.1942 ms|+19.48%|
|prepare均值|2.2701 ms|0.6247 ms|-1.6454 ms|-72.48%|
|regions均值|3.7961 ms|4.6866 ms|+0.8905 ms|+23.46%|
|三段均值合计|7.0628 ms|6.5021 ms|-0.5607 ms|-7.94%|
|tree P95|1.4474 ms|1.4031 ms|-0.0443 ms|-3.06%|
|prepare P95|3.1298 ms|0.7791 ms|-2.3507 ms|-75.11%|
|regions P95|4.6323 ms|7.3488 ms|+2.7165 ms|+58.64%|

### 3. 实际人工移动延迟

旧值仅来自 7.2.3 历史人工移动，非同条件 A/B；同一阶段平均和 P95 分列。GPU 总区间包含子区间，API 等待与 owner 执行重叠，均不可相加。

|阶段|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|帧间隔均值|21.3928 ms|41.5637 ms|+20.1709 ms|+94.29%|
|帧间隔P95|44.4529 ms|75.0119 ms|+30.5590 ms|+68.74%|
|API_JOIN均值|15.2991 ms|31.4349 ms|+16.1358 ms|+105.47%|
|API_JOIN P95|34.4539 ms|59.3989 ms|+24.9450 ms|+72.40%|
|API owner墙钟均值|未采/无同口径|31.6072 ms|—|—|
|API owner墙钟P95|未采/无同口径|59.6017 ms|—|—|
|API owner线程CPU均值|未采/无同口径|24.6464 ms|—|—|
|API owner线程CPUP95|未采/无同口径|46.8750 ms|—|—|
|宿主SCENE_SYNC均值|未采/无同口径|0.4498 ms|—|—|
|宿主SCENE_SYNCP95|未采/无同口径|1.0985 ms|—|—|
|GPU交接等待均值|未采/无同口径|1.6186 ms|—|—|
|GPU交接等待P95|未采/无同口径|8.1219 ms|—|—|
|GPU整段NativeLightingFrameFull均值|未采/无同口径|9.5982 ms|—|—|
|GPU整段NativeLightingFrameFullP95|未采/无同口径|18.8654 ms|—|—|
|GPU光照dispatch均值|未采/无同口径|1.2323 ms|—|—|
|GPU光照dispatchP95|未采/无同口径|4.1009 ms|—|—|
|GPU TLAS均值|未采/无同口径|0.2825 ms|—|—|
|GPU TLASP95|未采/无同口径|0.3930 ms|—|—|
|GPU upload均值|未采/无同口径|0.3830 ms|—|—|
|GPU uploadP95|未采/无同口径|1.2225 ms|—|—|

## 新修复授权与执行状态

用户随后明确要求立即修复并打开人工验收窗口，已覆盖前一轮退出后的停止点。原 API 代理在当前目录/分支修复上述三项，禁止 worktree/切分支。修复后必要定向检查、源码 GitHub→四模块 Maven Local、主线接入后启动一次可见窗口。此次不启用内存详情 census、NMT detail、VMMap 或 DEEP；保留 HUD 与摘要诊断供用户人工操作。当前仍无修后实测 FPS。

## 本批三项修复已落盘，待正式制品与人工验收

1. 受影响路径两阶段规划最终 roots/owners，避免任意拓扑变化全树扫描；局部删插复用 8 事务、25000 源/49999 节点，frontier 最多 23。保留 source2114 与混合旋转删插正确性。
2. BLAS spare 数量上限 64→1024，但字节预算仍为 64 MiB；双队列 fence 完成后，单次回收 mesh 上限 8→128。没有增加该池字节预算，没有提前修改还在使用的旧资源。真实 JNI 大于64项复用断言仍在检查。
3. API resource census 改为显式双开关 MEMORY_DIAGNOSTICS + MEMORY_RESOURCE_CENSUS。普通验收不再进行逐资源驱动查询、字符串/map及抓栈；主线启动器显式清为0，内存专项才置1，避免继承旧profile shell。OFF/default/census三模式通过。

以下为新的混合夹具微基准（42191源、4096 refit+128删插），与前文纯refit夹具不同，不能跨表拼接。两边正确性均通过；原生发布/人工运行尚未完成，不表示MC FPS已恢复。

|阶段|7.3.1旧值|修复候选新值|绝对差|变化|
|---|---:|---:|---:|---:|
|tree均值|1.490030 ms|1.428000 ms|−0.062030 ms|−4.16%|
|prepare均值|0.723572 ms|0.699313 ms|−0.024259 ms|−3.35%|
|regions均值|6.798410 ms|7.342370 ms|+0.543960 ms|+8.00%|
|regions P95|10.097400 ms|9.298500 ms|−0.798900 ms|−7.91%|

混合均值尚有退化，不能宣称区域更新全面改善；正在检查重复旧根收集/排序。主线依赖已预接入7.3.2，尚待正式GitHub→Maven Local交付后执行运行身份核验与一次人工启动。

## 用户要求整体架构修复：暂停小修交付

最终epoch入队去重候选同mixed夹具：tree 1.491720→1.640850ms（+10.00%）、prepare 0.692997→0.777409ms（+12.18%）、regions 6.784280→6.445900ms（−4.99%）；三个顺序CPU阶段均值合计8.968997→8.864159ms（−0.104838ms/−1.17%）。regions P95 8.6087→8.2968ms（−3.62%），P95不相加。单个稀疏索引局部访问下降，未变成整体大收益。

真实JNI 128 mesh目标复用测试已通过：一次命中128、池实际128项/8MiB、6个fresh identity帧，Job峰2.032GB/wall5.984s；这是实际资源复用正确性/计数证据，仍不是MC FPS。

用户随后明确要求宏观架构和整体收益，原API代理已暂停7.3.2发布。当前未发布新制品、未启动本批人工客户端，主线依赖保持已发布7.3.1。优先核对固定SDK原始HEAD的CreateBlases、UpdateSkinnedBLASs、UpdateTLAS与桥接memory分支，复用已有动态AS与框架执行能力，保留必要宿主delta和光源/输出接口。GPU在飞帧双队列安全与本帧场景语义不变。下一次交付要看端到端提交链与实际人工移动，不用局部微基准代签。
