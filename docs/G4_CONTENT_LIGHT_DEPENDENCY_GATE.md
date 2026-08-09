# G4 内容、Light Ticket 与依赖 Fanout 门

审计日期：2026-07-27；累计重验：2026-08-09
审计仓库：`<local-root>\code\MCVulkanRT`
权威指南：`MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`

## 结论与边界

`G4 - 内容、light ticket 与依赖 fanout 门` 在 host 与真实 Minecraft 累计 scope 内为 `PASS`。
当前最终证据、候选身份、bounded-slice fanout 根因修复、JFR/NMT 和诚实边界见
[`G0_G4_CUMULATIVE_ACCEPTANCE.md`](G0_G4_CUMULATIVE_ACCEPTANCE.md)。G0-G4 在同一工作树中
联合复验；full Chunk 内容代次、延迟 light Runnable、
`runLightUpdates()` commit 边界、Section 四域 revision、边界/biome/light fanout 与 exact
27 邻域版本向量已经形成可验证闭环。

本门不创建 Minecraft immutable snapshot、mesh/material/BLAS/TLAS、SceneTransaction、
frame/lease 或 presentation owner。G5-G12 和最终 1000/500 FPS replacement cutover 仍为
`BLOCKED`；G4 的 host 吞吐不能冒充最终 GPU/画面性能。

## 因果架构

```text
packet method HEAD
 -> allocate monotonic light ticket + primitive ThreadLocal context
 -> successful CHUNK_LOAD callback emits packet-applied(ticket)
 -> queueLightUpdate argument is wrapped
 -> wrapper emits QUEUED before vanilla enqueue
 -> complete vanilla Runnable returns -> STAGED(ticket)
 -> ClientLevel.update RETURN after runLightUpdates -> COMMIT_BOUNDARY

G2 sequence-preserving primitive queue
 -> G3 coalesced final-state membership reconciliation
 -> bounded G4 primitive FIFO
 -> RtContentDependencyTracker (event orchestration)
    -> RtLightTicketLedger (ticket lifecycle)
    -> RtDependencyFanout (revision/fanout)
    -> RtDependencyStampFactory (exact capture/validation)
```

关键约束：

- full packet ticket 只在成功 `CHUNK_PACKET_APPLIED` 后与最终 `chunkGeneration` 绑定；
  out-of-range packet 的 Runnable 即使执行也只能成为 stale。
- 连续同坐标 packet 在 G3 中逐次推进 generation；G4 只允许该 reconciliation frontier
  的最后一个 packet ticket 成为 expected，较早 ticket 可观测地 superseded/stale。
- `LIGHT_DATA_APPLIED` 只在完整 vanilla Runnable 正常返回后产生，因此 apply/enable 抛出时
  不会伪造 STAGED。
- STAGED 不改变 `lightRevision`。只有其后的 `ClientLevel.update()` RETURN，即
  `runLightUpdates()` 已返回，才提交仍匹配 generation 的 ticket。
- 独立 light/block/biome/BE 事件在进入延迟 G4 FIFO 时捕获当时 owner generation；若该 key
  已有 membership debt，则显式等待本次最终 generation。这样同一 drain 批次中先 mutation、
  后 unload/reload 的旧事件也不能误绑定 replacement。
- world transition 清空 content FIFO、ticket ledger、staged light 与 reconciliation token；
  resource/config epoch 保持进程内单调。

## Revision 与依赖模型

每个 active Section 独立持有：

- `geometryInputRevision`
- `shadingInputRevision`
- `lightRevision`
- `biomeTintRevision`

分类与 fanout：

- full Chunk 内容替换：owning Chunk 全 Section 内容 revision，并失效潜在 27 邻域读取者；
- 单方块/流体状态变化：按该 BlockPos 的 `±1` block 读取范围精确扩展，Section 边界最多
  影响 8 个实际 active Section；
- BE owner/content 成功变化：所属 Section geometry+shading；
- biome replacement：3×3 Chunk 列所有 active Section biome+shading；
- committed light mask/full ticket/vanilla Section light dirty：先按 commit boundary 合并 source，
  再对 3×3×3 active Section 去重 fanout，light+shading 各推进一次。

纯 light 和纯 biome 反例测试都断言 geometry revision 不变。这个分类描述 MC 输入语义；后续
G6/G7 若受 0.3.0 通用 MeshAsset 粒度限制产生 mesh write/BLAS，必须另记 performance debt；
0.3.0 instance packed-light 的窄路径不得被错误升级为 overlay/tint 的通用结论，不能篡改
G4 语义或谎称已经消除 BLAS。

`RtDependencyStamp` 捕获 level/resource/config epochs，以及中心 27 邻域每个 Section 的 record
generation 和四域 revision。缺失邻居以固定零 sentinel 表达。64-bit fingerprint 只用于诊断；
正确性校验逐项精确比较全部向量，绝不以哈希相等作为通过证据。任一 active 邻居尚未满足其
full-light expected ticket 时，stamp capture 直接拒绝且在预检阶段不分配数组。

## 有界资源与可观测性

- G4 FIFO：`65,536` 个预分配 primitive slot；满时永久 fail closed，不等待、不覆盖。
- light ledger：最多 `65,536` 个 packet ticket；重复、非法或容量耗尽 fail closed。
- 单写 mutation 路径无文本格式化、文件 I/O、GPU 调用或 Minecraft live-object retention。
- fanout 使用复用的 primitive set 去重；block 热路径不创建每事件对象。
- 一个 bounded maintain 调用内，所有输入先登记 primitive target，再按
  `geometry -> biome -> light -> shading` 一次发布；同一 Section/域批内只推进一次，跨批仍推进新 revision。
- Section-light dirty 按最新 sequence 排序合并，只消费已越过 commit boundary 的有序前缀；
  不再要求普通内容 FIFO 全空，因此持续输入不能永久饿死已提交 light。
- runtime snapshot/report 将总 content debt、primitive FIFO 与 staged Section-light set 的
  当前值/峰值分开报告，并包含 expected/staged/committed、stale/superseded、
  四类 mutation、三类 fanout、stamp capture/validation/rejection、resource epochs 和 gate failure。
- 预期 stale ticket 只计数并拒绝，不使 gate FAIL；schema/容量/线程/reconciliation 错误永久 FAIL。

## Host 门禁

执行入口：

```powershell
.\gradlew.bat rtContentDependencySelfTest
```

覆盖：

- full ticket expected→STAGED→COMMITTED，commit 前不得 ready；
- 连续同坐标 full packet、light backlog 与旧 ticket 晚到；
- 独立 light packet commit 前后 revision，geometry 反例；
- unload/re-add replacement 与旧 incremental ticket；
- BlockPos 位于 Section 边界时 owning/adjacent fanout；
- 3×3 biome fanout，biome geometry 反例；
- 完整 27 邻域 stamp，任一对角邻居变化拒绝旧 stamp；
- model resource/render config epoch invalidation；
- 1,000,000 次 MC-like block mutation steady-state 吞吐、P95、最大批次与分配。

2026-08-09 累计重验的 host 结果：

```text
G4_HOST_PASS events=1000000
eventsPerSecond=15979648
allocatedBytes=5952
p95BatchNanos=313200
maxBatchNanos=945600
```

该测量区约 1,598 万事件/秒，4096-event P95 0.3132 ms，最大 0.9456 ms，分配 5,952 B。
机械阈值为至少 100 万事件/秒、P95 不高于 5 ms、steady-state 分配不高于 65,536 B。

## 真实 Minecraft、JFR 与 NMT 联合证据

以下 2026-07-27 数据保留为历史样本；当前有效的 2026-08-09 G0-G4 累计 smoke、最终
`stale=0` 分类、债务峰值/清零时间、JFR/NMT 和 JAR entry 等价证明，以
[`G0_G4_CUMULATIVE_ACCEPTANCE.md`](G0_G4_CUMULATIVE_ACCEPTANCE.md) 为准。

最终候选 remapped/deployed JAR SHA-256：
`8CECDAD42A7BAA328FD9A95DBDD9571AB570E9FF0E32FE80DF1E6517C0C54A3F`。
在 2560x1440、view distance 32、1536-block/32 blocks-per-second traverse、block mutation
与 dynamic view 后追加 settle 窗口。最终连续周期：

```text
G2 accepted=consumed debt=0 overflow=0 sequence/thread/external failure=0
G3 pending=0/0/0 retiring=0 tombstones=0 reclamationDebt=0
G3 p95Reconcile=0.750 ms max=0.8340 ms secondMax=0.5567 ms
G4 pendingTotal=0 contentQueue=0 stagedSectionLights=0 frontiers=0 tickets=0
G4 peaks total=71006 contentQueue=11659 stagedSectionLights=59347
G4 invalid=0 missingFrontier=0 invalidPacketTicket=0 membershipReleaseFailures=0
```

NMT/live histogram：最终 live heap `1,103,904,368 B`；MCVulkanRT 保留 `3,725`
Chunk、`89,400` Section、`10` entity、`763` BE records，精确对应当前 owner cardinality，
其中 Section records 约 `9.55 MiB`。工作集峰值约 `3.49 GiB`，但没有旧 generation、
tombstone 或 reclamation debt；主要 live/alloc owner 属于 vanilla integrated-server chunk、
tick/light 和 Vulkan raster 路径。JFR 与 NMT：

- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785090367.jfr`，
  SHA-256 `AE0C2FC8600D87FF1D14046278ED92F7AF10BE28BCE9CCF0BC3B0C7F1FE63839`；
- memory audit：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-33616.txt`，
  SHA-256 `E0AF520206CB5AD7C05D177B7504787D71F532D3EA285AE19028BA3E80D545D6`；
- harness 仍因 G5+ runtime dispatch/TLAS/presentation markers 未实现而返回 1；这没有被写成
  完整 replacement smoke PASS。

## 排障路径

出现旧画面、light 提前 ready 或 snapshot stale 时，按以下稳定字段顺序定位：

1. G2 `sequence/type/subject` 是否守恒，overflow/thread/external failure 是否为零；
2. G3 `levelEpoch/chunkGeneration/section generation` 和 reconciliation debt；
3. G4 `expected/staged/committedLightTicket/lightCommitSerial`；
4. 该 Section 四域 revision 与 dependency stamp 中第一个不匹配槽；
5. resource/config epoch 是否变化；
6. `staleTickets/supersededFullPackets` 是否对应预期 ABA，或 `invalidContentEvents` 已使 gate FAIL。

因此 ticket 错配、commit 边界、邻域变化、reload 与 world ABA 可在进入 G5 前被定域；无需从
shader、最终画面或 Provider 内部 BLAS/TLAS 倒推根因。

## G5 累计复验状态

G5 已消费本门 ready record 与 exact dependency stamp，并在复制后重新精确校验。worker 只读
primitive-only immutable snapshot，不持有 live `LevelChunk`、BlockEntity、atlas、renderer 或
mutable collection。G4 的 ticket/fanout/stamp 测试仍在同一 `check` 图中累计执行；细节见
`G5_IMMUTABLE_SNAPSHOT_GATE.md`。该阶段当时严格停止在 G5；当前累计 G6 分类、G7 host
asset 与 G8 transaction 结果分别见 `G6_SEMANTIC_EXPRESSIBILITY_GATE.md`、
`G7_HOST_ASSET_COMPILATION_GATE.md` 与 `G8_SCENE_TRANSACTION_GATE.md`。
