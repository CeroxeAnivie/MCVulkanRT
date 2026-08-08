# G3 成员 Registry 与 ABA 门

> 历史快照：本文件保留早期 G3 实现的 host/smoke 记录，不能作为当前候选结论。当前 G0-G3 联合证据、候选 hash、JFR/NMT/内存路径和 `firstFailure=NONE` 契约见 [`G0_G3_CUMULATIVE_ACCEPTANCE.md`](G0_G3_CUMULATIVE_ACCEPTANCE.md)。

审计日期：2026-07-26
审计仓库：`<local-root>\code\MCVulkanRT`
权威指南：`MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`

## 结论

`G3 - 成员 registry 与 ABA 门` 在明确限定的 Chunk/Section/entity/BlockEntity
membership scope 内为 `PASS`。G0 引用、G1 生命周期、G2 原始事件运输与 G3
final-state reconciliation 已在同一最终工作树中联合复验。

本门证明：G2 的有损 Chunk/Section/BE hints 会先回查当前 Minecraft owner；稳定 world
key、`levelEpoch`、单调 record generation、`ACTIVE/RETIRING/TOMBSTONE` 与精确 retirement
acknowledgement 能阻断同 key replacement 的 ABA；实体 membership 使用 tracking owner
callback 与 UUID，而不是可见列表或 Java object identity。

本门不拥有 G4 的内容 revision、light ticket 或 27 邻域 dependency stamp，也不拥有
G5-G12 的 snapshot、资产、BLAS/TLAS、scene/frame revision、lease/presentation 或最终
1000/500 FPS replacement cutover。后者仍为 `BLOCKED`。

## 架构与所有权

```text
G2 primitive events
 -> RtAuthorityReconciliationQueue (bounded, stable-key coalescing)
 -> MinecraftAuthorityWorldView (client-thread final owner state)
 -> RtAuthorityRegistry (single writer / level epoch / health)
 -> focused Chunk / Section / Entity / BlockEntity membership indexes
 -> immutable cold-path record view + bounded aggregate diagnostics
```

- Chunk key 为 packed `(x,z)`；Section key 为 packed `(x,y,z)`；entity 槽为非负 ID，
  generation 另行单调分配；BE 槽为 packed BlockPos，owner generation 指向 Chunk generation。
- `CHUNK_ADD_HINT/REMOVED/PACKET_APPLIED` 和 Section/BE hints 只触发 final-state reconcile；
  不按无序 set 的遍历方向直接改变生命周期。
- 同坐标首个 packet 的 Storage add 与 Fabric packet callback 是同一 admission 的两份证据，
  不重复生成 generation；同坐标后续 full packet 才是 refresh/replacement。
- entity move 不改变 identity generation；同 ID 不同 UUID 的 tracking start 分配新 generation；
  stale end/move 不得退休 replacement。
- retirement 只有精确 `(kind,key,levelEpoch,generation)` acknowledgement 才进入 tombstone；
  acknowledged tombstone 可在容量压力下回收，队列 token 同时携带 key+generation，旧 token
  不能误删新的同 key tombstone；未确认 `RETIRING` 永不回收。
- world transition 递增 `levelEpoch` 并清除旧索引/债务。所有下游 stamp 必须携带 epoch，
  因此旧世界回调和 completion 无法重新激活新世界记录。

## 原子性、容量与异常

生产上限固定为：Chunk `16,384`、Section `524,288`、entity `131,072`、BE
`262,144`；每次 Chunk final-state reconciliation 最多接受 `64` 个 Section、`4,096`
个 BE。

Chunk activation/refresh 采用两阶段、零热路径临时集合的原子预检：

1. 读取并缓存该 Chunk 所有 Section final emptiness 与 BE `(BlockPos,typeId)`；
2. 校验返回数量、坐标 owner、type ID、单 Chunk 上限和所有子索引所需容量；
3. 只有全部预检成功，才推进父 Chunk generation、Section records 与 BE records。

因此 oversized owner、owner query exception、Section/BE 全局容量不足都在任何父/子 mutation
前 fail closed；不会留下 ACTIVE 父记录配不完整子记录的半状态。错误保留稳定 code、subject、
expected/actual、event type、sequence、epoch 和线程证据。错误 client thread、非法类型/范围、
reconciliation exception、capacity exhaustion 永久使 gate FAIL；正常 stale 事件只计数且不修改
当前状态。

## 机械测试与故障注入

最终 clean 联合命令：

```powershell
.\gradlew.bat clean check rtRendererProviderLifecycleSelfTest build --console=plain
```

结果：

```text
G1_HOST_PASS commandsPerSecond=788167 maxQueueDepth=4096
G2_HOST_PASS eventsPerSecond=19243184 allocatedBytes=0
G3_HOST_PASS eventsPerSecond=8361606 allocatedBytes=80
G3 entity-batch max/second/P95=3.1334/1.9476/0.4927 ms
G3 Chunk-burst max/second/P95=11.5743/11.1655/1.5588 ms
G3 Chunk-reconcile max/second/P95=11.5684/11.1581/1.5000 ms
G1_PROVIDER_PASS open=0.9950 s close=57.6959 ms cleanupComplete=true
BUILD SUCCESSFUL
```

绝对最大值如实保留，不用平均值掩盖。两次约 11 ms 的 host-only Chunk burst 离群点没有被
判作稳态算法耗时；P95 是机械门槛，真实 Minecraft/JFR 是 stall authority。最终实机的第二
大值和 P95 均显著更低，且 authority 未进入 JFR CPU/分配热点。

自测覆盖：

- Chunk add、原地 full refresh、remove/add opposite hints、remove→add ABA、stale/matching ack；
- Section final emptiness 与相反 hints 收敛，不依赖 set 顺序；
- entity start/move/end、不可见不删除、同 ID replacement、world epoch stale；
- BE 初始 scan+LOAD confirmation、同位置同类型 replacement、full refresh 与 owner generation；
- queue key coalescing、4096 work/0.5 ms tick budget、debt/peak/work/latency diagnostics；
- Chunk/Section/entity/BE capacity exhaustion、acknowledged tombstone reclamation、stale token；
- oversized BE owner 不被遍历、Section/BE child capacity failure 零部分写入；
- impossible final state、owner exception、wrong thread、stale sequence；
- latency histogram 空样本、非法 percentile、每个 bucket 等号/+1ns、overflow bucket、
  nearest-rank P95/P96/P100。

smoke/JFR Python 工具回归为 `43/43 PASS`。

## 真实 Minecraft 与 JFR

最终候选 JAR SHA-256：
`EEF35A0D51EEEE59AC2168A767347564702BDBFCC7623B0B7B81198019EB30F1`。

运行条件：Minecraft 26.2、2560×1440、view distance 32、80 秒、managed block mutation、
dynamic view、1536-block residency traverse；进程由 harness 独占启动和终止。JFR：
`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785080820.jfr`，
`7,911,263 bytes`。

最终 G3 periodic 证据：

```text
verdict=PASS levelEpoch=2 membershipEvents=8255 pending=0/0/0
peakPending(chunk/section/be/total)=94/0/73/109
reconcilePasses=124 reconcileWork=90950 maxWork=2027
max/second/P95 reconcile=1.8394/0.8654/0.7500 ms
chunks=3725/3725 sections=89400/89400 entities=11/11 blockEntities=763/763
stale=0 invalid=0 wrongThread=0 capacityRejected=0 reconcileFailures=0
entityReplacements=0 blockEntityReplacements=0 firstFailure=null
```

最终 G2 periodic：`accepted=consumed=714,328`、debt 0、peak depth `60,873`、最大 drain
batch `4,096`、最大 drain `1.3534 ms`，overflow/sequence/thread/external failure 全为 0。

JFR：`jdk.DataLoss=0`、`activeSlowFrameCandidates=0`、`activeVisibleStalls=0`；authority
类没有进入采样 execution/allocation 热点。主要分配来自 vanilla Vulkan descriptor、Chunk
raster、光照 map clone 与世界保存。全录制 GC 最长 pause 与总 GC 活动属于当前 vanilla
宿主负载，不能反向归因给 G3；G3 自身最大/第二大/P95 已由独立 monotonic wall-time 指标直接
记录。

日志没有 Mixin/Injection/MCVulkanRT exception。离线账号的 HTTP 401/Realms/profile-key
错误与本 gate 无关。完整 smoke harness 返回 1，因为 G8-G12 takeover、world TLAS、GPU-shared
presentation markers 尚不存在；本报告没有把它写成完整 smoke PASS。

## 性能与可观测性结论

- G2 offer/drain 为预分配 primitive queue；host steady-state 分配为 0。
- G3 entity steady-state 2M event 测量为 80 B；Chunk burst 的约 24.38 MB 是建立
  4,225×24 持久 authority records 和预分配 per-Chunk BE sets 的留存成本，不是逐帧泄漏。
- reconciliation 同时受 `4,096 work` 与 `0.5 ms` admission check 约束；一次 owner query
  自身不可中途切断，因此实际 wall time可略超预算，但 debt 保留并在后续 tick 收敛。
- diagnostics 固定直方图、max/second-max、P95、debt/peak/failure counters；热路径不格式化
  文本、不写文件，reporter 是低频冷路径。
- 最大 authority 类 `RtAuthorityRegistry` 384 行，只负责编排/快照；Chunk、Section、entity、
  BE、reconciliation queue 与 histogram 分开拥有状态。未为了行数做无意义拆分，也未形成一个
  同时拥有 observer、registry、资产和 Vulkan 的巨类。

## 固定 Gate 报告

- scope：G0 references/capabilities、G1 lifecycle/single writer、G2 bounded raw events、G3
  final-state membership/ABA/retirement/capacity/diagnostics。
- tests：clean full build、G1/G2/G3 host gates、published Provider open/close、fault injection、
  80 秒 Minecraft、JFR/log、Python 43/43、artifact/dependency/hash/diff audit。
- resource debt：G2 最终 debt 0；G3 pending 0/0/0、retiring 0、tombstones 0；Provider
  `cleanupComplete=true`；harness-owned client 已终止。
- known gaps：G4-G12 未实现；没有内容/light/dependency stamp、immutable snapshot、资产、
  SceneTransaction、BLAS/TLAS、rendered revision 或 lease/presentation；未证明 1000/500 FPS。
- verdict：`PASS (G0+G1+G2+G3 joint closed scope)`；
  `BLOCKED (G4-G12 and final performance/replacement cutover)`。

## 历史阶段边界与当前状态

本报告形成时下一门只能是 G4，且当时严格停止在 G3。当前累计链已闭合到 G8；最新状态、
retirement acceptance 与 G9 交接边界见 `G8_SCENE_TRANSACTION_GATE.md`。
