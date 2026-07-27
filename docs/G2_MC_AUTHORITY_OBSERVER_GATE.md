# G2 Minecraft Authority Observer 与有界原始事件门

审计日期：2026-07-26
审计仓库：`<local-root>\code\MCVulkanRT`
基线提交：`917c04242cf54a3b017272934d48c134a085fa16`

## 结论

`G2 - MC observer 与有界原始事件门` 在严格限定的 observer/transport scope 内为
`PASS`。G0 引用完整性与 G1 Renderer 生命周期/单写提交门已在同一最终工作树中
联合重建并复验，没有发现能力、依赖、资源或性能回退。

本门只证明 Minecraft 权威边界能以真实、定长、预分配、有界、fail-closed 的原始
事件进入宿主，并能在重负载下保持明确的债务、延迟和故障证据。它不把 raw hint
提升为最终世界状态，不创建 G3 registry/generation，不提交 SceneTransaction，
不调度或呈现 RT frame，也不证明最终 replacement 已完成。

## 架构与边界

事件链固定为：

```text
Fabric owner callback / required semantic Mixin
 -> McAuthorityObservers
 -> McAuthorityObserverHub
 -> McAuthorityEventQueue (preallocated bounded MPMC primitives)
 -> client-thread McAuthorityObserverAudit
 -> bounded-rate McAuthorityObserverReporter
```

- `McAuthorityFabricBindings` 优先使用 Fabric 的 Chunk、entity、block entity 与 client
  tick owner callbacks；Mixin 只补公开事件没有覆盖的语义边界。
- observer 只复制 primitive/enum/registry ID/packed coordinate，不持有 live MC
  collection，不编译 mesh，不访问 Renderer/Provider，不做文件 I/O 或逐事件文本输出。
- 事件拥有 queue sequence 与 monotonic timestamp；G3 才拥有 level epoch、record
  generation 和最终状态收敛。G2 不伪造尚不存在的 revision。
- `CHUNK_PACKET_APPLIED` 忽略 Fabric 当前 TAIL 注入对越界拒绝包产生的 null chunk；
  拒绝包不是已应用的权威事实。
- `LevelExtractor.setLevel` 在实际字段写入后观察 null 与 non-null 两种转换，补足 Fabric
  level-change event 不包含 null transition 的缺口。
- `SECTION_EMPTINESS_HINT`、`BLOCK_BREAKING_COMMAND`、
  `PARTICLE_FACTORY_CREATED` 使用诚实名称，禁止下游把 hint/command/factory result
  当成最终 Section、破坏结果或粒子存活事实。

## 队列、性能预算与故障语义

| 项目 | 固定值/策略 |
|---|---|
| capacity | `262,144` (`2^18`) |
| logical event width | `96 bytes` |
| stored event fields | `88 bytes` |
| slot metadata | `8 bytes` |
| primitive reservation | `25,165,824 bytes` |
| producer model | MPMC；生产契约仍要求 MC client thread |
| consumer model | 唯一 client-thread consumer |
| per-tick drain budget | `4,096 events` |
| admission | O(1) non-blocking；满队列立即拒绝并计数 |
| overflow policy | 永久 `FAIL`，不覆盖、不静默丢失 |

`4,096` 不是随意常数。首次实测发现“单 tick 最多排完整队列”在视距 32 启动突发中
排空 `17,397` 条并占用 `4.3123 ms`，不符合低窗性能目标。收紧后最终真实样本的
最大排空为 `0.8403 ms`。队列大容量仅作为突发吸收带，不再被解释为单帧预算。

临时非零 debt 是 `DRAINING`，不是终局失败；持续清零一秒后报告
`debt-cleared/PASS`。overflow、非法类型/序列、错误 producer/consumer thread、
安装失败、激活前事件和外部故障仍永久 `FAIL`。报告包含 accepted/consumed/debt、
drain passes、peak depth、max batch、max drain nanos、type mask、逐类型计数和全部
failure counters，状态含义与内部 gate 完全一致。

## Observer 覆盖

- Chunk：add hint、successful packet apply/refresh、remove。
- Section/block/biome/light：emptiness hint、block state、biome replacement、full/light
  packet queued、light data applied、`ClientLevel.update` commit boundary、section light dirty。
- Entity/BE：tracking add/remove、Section move、BE add/remove。
- Resource/lifecycle：null/non-null level transition、model/entity renderer/BE renderer reload、
  render config invalidation。
- Frame environment：camera、fog、lightmap colors/effects、sky、weather。
- Transient raw facts：block-breaking command、level event、particle factory result。

所有 12 个 required Mixins 使用 `required=true`、`defaultRequire=1`。最终 Minecraft
日志没有 `InjectionError`、`InvalidMixin`、Mixin apply failure、缺失方法或字段错误。

## 机械与故障测试

最终 clean 联合构建：

```text
G2_HOST_PASS events=2000000 eventsPerSecond=20305516 allocatedBytes=0
G1_HOST_PASS commands=100000 commandsPerSecond=820098 maxQueueDepth=1320
G1_PROVIDER_PASS openNanos=1892461400 closeNanos=70515600 cleanupComplete=true
BUILD SUCCESSFUL
```

G2 host gate 覆盖：

- 非法 capacity、null event type、负 drain limit 不产生债务。
- empty/full/wrap-around、240,000 event burst、accepted/consumed 守恒。
- consumer 抛异常时 slot 在 `finally` 中 release，后续事件仍可进入。
- 4 producers 并发发布 65,536 条事件，sequence、12 个字段、去重和守恒无撕裂。
- overflow 即使排空后仍永久失败；peak depth 保留。
- producer/consumer thread violation 与 external failure 永久失败。
- 每 tick 只排 4,096 条，剩余 debt 精确保留并在后续 tick 清零。
- 250,000 次 offer/poll 分配采样为 0；2,000,000 event 吞吐硬门槛通过。

smoke/JFR Python 工具回归为 `43/43 PASS`。

## 真实 Minecraft 与 JFR

最终候选条件：Minecraft 26.2、2560x1440、render distance 32、80 秒
observation-only、managed block mutation、dynamic view、1536-block residency traverse。

最终正常关闭快照：

```text
accepted=800782 consumed=800782 debt=0
drainPasses=1736 peakDepth=93221
maxDrainBatch=4096 maxDrainNanos=840300
overflow=0 sequenceViolations=0
producerThreadViolations=0 consumerThreadViolations=0 externalFailures=0
```

- peak depth 为容量的 `35.6%`；启动洪峰约 9 秒后在持续接收事件时清零。
- 日志只出现一次 `debt-start/DRAINING` 和一次稳定 `debt-cleared/PASS`；之后 30 秒
  periodic 与 client-stopping 均为 PASS。
- active JFR：`3,494` 个 Java execution samples；authority offer/poll 合计 `8`
  samples，约 `0.229%`。
- active JFR 没有 authority allocation stack；13 个 queue primitive arrays 只在冷启动
  预分配阶段出现。
- `jfrDataLossBytes=0`、`activeSlowFrameCandidates=0`、
  `activeVisibleStalls=0`。
- JFR SHA-256：
  `AFF1CCF06384C82DD1C837BDA65BE4F208FBB2FE53363458D9329F1FE9A2176C`。

旧完整 smoke harness 仍会因 G0 已删除的历史 bridge/takeover/RT replacement markers
返回非零；这不是 G2 PASS，也没有被记录成 PASS。本报告只使用真实运行、Mixin、G2
队列和 JFR 的本门直接证据。

## 制品、依赖与整洁度

- 最终 remapped/source/deployed mod JAR SHA-256：
  `4175281495AD97DF4DE6739FA6C22F83B46D52CF5D6EE0469F90FA8DE789EE3D`。
- Minecraft runtime JAR SHA-256 保持：
  `40896EE9F1E2BEC3C934DAAC7E93D41E9E3D9C2F8AE0CA366D52FFBFD1AFA290`。
- 最终 JAR：94 entries、30 nested JARs、0 duplicate entries；Fabric metadata、required
  Mixin config、G1/G2 classes 和 build identity 均存在。
- 本节原始 G2 候选的 runtime dependency graph 将完整 LWJGL family 统一解析到 `3.4.2`；
  当时 Renderer 固定为 Maven `renderer-api/core:0.2.0`，Fabric lifecycle events 为
  `4.1.3+4575b05f9e`。
- G2 最大生产类为 202 行 queue，最大 Mixin 为 160 行；职责按 queue/hub/audit/
  reporter/binding 和 owner-specific Mixins 拆分，没有新增巨类。

## 固定 Gate 报告

- scope：MC authority callbacks、定长 raw event schema、bounded primitive queue、
  client-thread audit、fault counters、bounded drain、controlled diagnostics。
- source revision：MCVulkanRT base
  `917c04242cf54a3b017272934d48c134a085fa16` 加当前 G0-G2 工作树；Minecraft 与
  RTRenderer 来源当时以 G0 固定哈希/Maven `0.2.0` 为准。当前累计 G0-G7 候选已升级并
  重新验证 Maven `renderer-api/core:0.3.0`；当前版本/制品身份以 G0 报告为准。
- tests：clean `build`、G1/G2 host gates、发布 Provider lifecycle、4-producer MPMC、
  zero-allocation/throughput、真实 Minecraft 80 秒、JFR、Mixin/log、dependency、artifact、
  hash、Python `43/43`、`git diff --check`。
- fault injections：非法输入、full/overflow、consumer exception、wrong producer/consumer
  threads、external/install/early failure、concurrent field tearing、wrap-around、bounded-drain
  retained debt、verdict `DRAINING/PASS/FAIL` 一致性。
- performance sample：G2 `20,305,516 events/s`、allocation 0；真实 max drain
  `0.8403 ms`；active CPU samples `8/3494 = 0.229%`；无 active allocation/stall。
- resource debt before/after：生产 queue 固定 primitive reservation
  `25,165,824 bytes`；启动 peak debt `93,221 -> 0`；shutdown `800,782/800,782`；
  Provider cleanup complete；smoke-owned client graceful exit。
- known gaps（本报告形成时）：G3-G12 未开始；raw hint 尚未按 Storage/owner callback 收敛为 generation
  record；本次真实负载未触发 Chunk remove、Section emptiness、biome replace、standalone
  light packet、BE remove、block-breaking、level event、particle factory 八类事件；未证明
  SceneTransaction、BLAS/TLAS、GPU lease、视觉 replacement 或 1000/500 FPS。
- verdict：`PASS (G2 bounded authority observer scope)`；
  `PASS (G0+G1 jointly revalidated)`；
  `BLOCKED (G3-G12 and final performance/replacement cutover)`。

## 历史阶段边界与当前状态

本报告形成时下一门严格是 G3，且当时停止在 G2。当前 registry、snapshot、semantic classifier
和 host asset compiler 已累计闭合到 G7；最新状态见 `G7_HOST_ASSET_COMPILATION_GATE.md`。
G8 transaction assembler、frame coordinator 和 presenter 仍未实现。
