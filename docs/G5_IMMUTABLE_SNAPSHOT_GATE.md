# G5 不可变 Snapshot 门

## 2026-08-09 累计重验结论

当前权威结论见 `G0_G5_CUMULATIVE_ACCEPTANCE.md`。本轮以 RTRenderer API `0.5.2`、
`SNAPSHOT_ONLY` 隔离拓扑和真实 Minecraft 数据重新验收，不再复用下方 2026-07-27
“factory 已安装但没有 live capture”的旧结论。

最终候选 JAR SHA-256 为
`0DE946DA107AF2342F5A9BC90A8D7782C8137A3845592C96B1FBC613FE40907F`。自动进入
render distance 32 的复用世界后运行完整 40 秒，G4 debt 从峰值 `60,267` 收敛为零；G5 从
G4 ready owner 捕获并关闭 `64/64` 个真实 Section，`attempts=captured=released=latencySamples=64`，
active lease、invalid/source/wrong-thread/backpressure/stale、release failure 均为零。

这里的 64 个样本是交接与所有权证据，不是全世界编译完成证据。auditor 达标后停止抽取；其余
Section eligibility 继续由固定容量、按 key 合并的 ready owner 持有，并在 registry shutdown 清理，
相关 retained 成本已由 histogram/NMT 覆盖。全 RD32 持续收敛速度和终态 ready debt 必须由 G7
单独证明，不能从 G5 target 外推。

真实复制性能必须与 synthetic source 分开解释：本轮 live P95 固定直方图上界为 `5 ms`，
max/second-max 为 `6.8243/6.7837 ms`；synthetic 累计门为 `15,743 captures/s`、
`2,016 B/capture`、P95 `250 us`、max/second-max `394/353.9 us`。live 复制没有进入主导 JFR allocation/
execution top，且 `activeSlowFrameCandidates=0`、`activeVisibleStalls=0`，但这些证据不能外推为
G7 冷启动吞吐或 G12 最终 FPS。

最终 peak working set 为 `3,708 MiB`，Java heap committed `2,269,184 KiB`，live histogram
`1,233,262,576 B`，NMT committed `2,764,371 KiB`。上一候选的 `4,278 MiB` 与
`2,850,816 KiB` heap commit 没有复现；两次 G5 的 MCVulkanRT 命名 retained bytes 分别为
`18,473,712/18,473,624 B`，证明高峰来自 G1/JVM 自适应 commit，而不是 G5 owner、lease 或
逐 capture 留存增长。128-slot pool + trace 的固定 primitive payload 是 `43,100,160 B`，必须
单列，不能因 primitive array 在 histogram 中没有宿主类名而漏报。

以下内容保留为历史设计与旧候选证据；其中数值若与本节冲突，以本节和累计验收报告为准。

审计日期：2026-07-27
审计仓库：`<local-root>\code\MCVulkanRT`
权威指南：`MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`

## 结论与边界

`G5 - immutable snapshot gate` 在 host immutable-input scope 内为 `PASS`。G0-G5 在同一
源码、RTRenderer 0.3.0 resolved dependency 和候选 JAR 上累计复验。G5 只建立从 G4 ready
record 到 worker-safe primitive snapshot 的交接，不编译 MeshAsset，不调用 `SceneTransaction`，
不拥有 BLAS/TLAS/frame/lease/presentation，也不推进 G6。

## 根因与架构

vanilla `SectionCopy` 只复制 block palette；BE value、light engine 和 tint service 仍是 live
对象。把它长期交给 worker 会在 Chunk unload、light commit、biome tint 或 BE mutation 后产生
数据竞争和混代。因此 G5 不包装 `SectionCopy`，而是在 client thread 同步读取并复制：

```text
G4 ready record + exact 27-neighbor dependency vector
 -> RtSnapshotFactory (single client-thread admission)
 -> MinecraftSnapshotSource (synchronous live reads only)
 -> RtSectionCaptureWriter (shape/range/duplicate/ownership validation)
 -> fixed RtSectionSnapshotPool lease
 -> primitive-only RtSectionSnapshot for workers
 -> close -> versioned free-list slot return
```

Section payload 是目标 16³ 加一格 halo（18³），覆盖 vanilla block/fluid 邻域读取，而不是复制
27 个完整 Section。中心 16³ 另存确定性 model seed 和 grass/foliage/dry-foliage/water tint；
halo 每格保存 block-state ID、fluid-state ID 和 vanilla packed block/sky light；BE 只保存排序后的
BlockPos。Entity/BE snapshot 保存稳定 type/UUID、transform/bounds、block-state ID、packed light
等 primitive 值，renderer-specific pose/state schema 留给 G6。

每个 Section `RtSnapshotTaskStamp` 精确保存：level/record/owner generation、last mutation、
origin/resource/config epochs 和完整 `RtDependencyStamp`。copy 前后比较 authority record、origin
epoch 并逐项验证 dependency vector；fingerprint 只用于 trace，绝不作为正确性证据。

## 内存、线程与异常

- production Section pool：32 slots；单 slot `210,984 B`，固定总 payload `6,751,488 B`。
- production trace：65,536 entries；primitive payload `4,325,376 B`；pool + trace 固定
  primitive payload 合计 `11,076,864 B`（约 10.56 MiB）。这些数字不含 JVM 对象头和对齐，
  所以实机内存结论仍须结合 live histogram/NMT，而不能把 raw payload 冒充 retained heap。
- pool 满返回 `BACKPRESSURE`，不阻塞 client thread，不动态扩容。
- slot 使用 48-bit version + 16-bit index 的原子 free-list head，lease token 阻止 stale close/ABA。
- source 缺格、重复格、非法 ID/light/tint、错 Section BE、重复 BE 均为 `INVALID_SOURCE`。
- source 异常为 `SOURCE_FAILURE`；revision/epoch 变化为 `STALE`；错误线程为 `WRONG_THREAD`。
- invalid/source/thread/lease 错误永久 fail closed；预期 not-ready/backpressure/stale 只计数。trace
  采用声明的 overwrite-oldest 策略，覆盖数必须报告但不会让无限期运行必然 FAIL；聚合计数永久保留。
- close 后访问拒绝；factory shutdown 停止新 capture，并要求 active lease debt 已为零。
- runtime 只在受控 install/stop 导出文本；热路径 trace 是 65,536-entry primitive ring，
  overwrite-oldest 且覆盖总数单独可观测。

## 机械与故障门

执行入口：

```powershell
.\gradlew.bat rtSnapshotFactorySelfTest --no-daemon --console=plain
```

覆盖：live source 修改/卸载后 worker 读取不变；同 seed 跨 slot reuse 确定；16³ 最大 BE set；
完整 halo 与中心覆盖；复制期间 G4 依赖变化；缺格/重复/异常；pool backpressure；stale close/slot
ABA；use-after-close；entity UUID/type/NaN/bounds/负 ID；BE type/state/light；stamp kind 错配；
post-copy authority 异常释放；wrong thread；trace 覆盖窗口；零债务/活跃 lease shutdown。

当前专项代表性结果：

```text
captures=1000
capturesPerSecond=10951
allocatedBytes=2041656
allocatedBytesPerCapture=2041
p95Nanos<=250000
maxNanos=302900
secondMaxNanos=291100
testPoolBytes=843936
```

机械门：至少 1,000 captures/s，P95 不高于 3 ms，单次分配不高于 4 KiB，测试 pool 不高于
8 MiB，结束 active leases 为零。这里的测试 source 计算 synthetic block/fluid/light/tint/seed，
所以该吞吐是 host ownership/validation 上界；真实 Minecraft source 的 wall-time、GC/JFR 与动态
飞行场景必须在累计 smoke 中另报，不能用 synthetic 结果冒充最终 snapshot 抽取或 GPU FPS。

## 累计 G0-G5 与实机证据

最终源码执行 `check + rtRendererProviderLifecycleSelfTest + build`：G1 `1,563,888 commands/s`；
G2 `30,304,224 events/s`、allocation `0`；G3 `17,323,216 events/s`、热循环 allocation `80 B`、
retirement allocation `0`；G4 `17,867,576 events/s`、P95 `0.2919 ms`、最大 `0.4025 ms`；
G5 如上。此前相邻联合运行的 G4 最大值曾出现 `1.1581 ms` 与 `1.2929 ms`，没有被 P95
隐藏；最终运行已收敛且所有运行均无债务/分配回退，但这些极值仍保留给后续 JFR/真实链归因。
Provider 真正 open/close 为 `653.6523/48.4792 ms`，`cleanupComplete=true`。最终 remapped JAR
SHA-256 为 `4021E4487437C8910D6EB404D90165F168957B2936E30D334B5E1F01C2CF3909`，175 entries、
0 duplicate entries，嵌入 `renderer-api-0.3.0.jar` 和 `renderer-core-0.3.0.jar`。

按用户要求未重复启动 Minecraft；复用本轮在最后几处诊断/异常不变量收紧前完成的实机 smoke：

- G5 production factory 已安装：32 slots、`6,751,488 B` pool、65,536 trace capacity；live
  histogram 为 32 个 pool slot、1 个 factory/diagnostics/trace/pool/source/capturer，live
  `RtSectionSnapshot` 为 0，即 active lease debt 为 0。
- G2 `accepted=consumed=736,555`、debt/overflow/thread/external failures 全 0，最大 drain
  `2.2698 ms`；G3 active owner 为 3,725 Chunk、89,400 Section、10 entity、763 BE，pending/
  retiring/tombstone/reclamation debt 全 0；G4 pending/frontier/ticket/staged debt 全部收敛为 0。
- peak working set `3,639 MiB`，最终 heap used 约 `1.153 GiB`；NMT committed 总量
  `2,955,227 KiB`，Java heap committed `2,482,176 KiB`。未发现相对 G0-G4 候选的新增失控增长。
- JFR：`mcvulkanrt-smoke-1785123058.jfr`，SHA-256
  `B3255AA180B41262B0D596616129053005EAFF1680A924F04A04FC6D0AF5C4D4`；NMT：
  `mcvulkanrt-memory-audit-11016.txt`，SHA-256
  `6B56D43BB6E6472F3405B457E145929B11DFB4F1070613C88F964D31F87C6863`。

这次实机运行没有 G5 capture 样本，因为 G6 consumer 尚未实现；它能证明生产固定对象有界、
无 active lease 且 G0-G4 未回退，不能冒充真实 Minecraft snapshot 抽取性能。烟测也缺少最终
replacement acceptance marker，这是停在 G5 的预期边界，不得伪报 G12/1000+ FPS cutover。

## 可排障性

每次 attempt 有 capture ticket、kind/key、status、level/generation、dependency fingerprint、
monotonic duration。聚合同时报告 captured/notReady/backpressure/stale/invalid/sourceFailure/
wrongThread/closed、release/releaseFailure、active/peak leases、P95/max/second-max、pool/trace/total
fixed payload bytes 与 trace overwrite。排障顺序是 G2 sequence/debt → G3 generation → G4 ready/stamp → G5 capture
ticket/status/first vector mismatch；无需从 shader 或 Provider 内部倒推。

## 已知边界

- G5 没有定义完整 entity pose、animated BE 或 material/resource semantic closure；这是 G6 输入分类。
- G5 没有测量 API apply、GPUScene upload、BLAS/TLAS 或 presentation。
- 最终 replacement cutover 仍为 `BLOCKED`；本阶段当时严格停在 G5，当前累计 G6 分类、
  G7 host asset 与 G8 transaction 结果分别见 `G6_SEMANTIC_EXPRESSIBILITY_GATE.md`、
  `G7_HOST_ASSET_COMPILATION_GATE.md` 与 `G8_SCENE_TRANSACTION_GATE.md`。
