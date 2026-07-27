# G6 语义可表达性门

审计日期：2026-07-27
审计仓库：`<local-root>\code\MCVulkanRT`
权威指南：`MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`

## 结论与边界

`G6 - semantic expressibility` 在“分类完整、映射无损、阻塞诚实、债务可追踪”的 scope
内为 `PASS`。封闭 inventory 的 67 个字段均恰好得到一个 `SUPPORTED` 或 `BLOCKED`，没有
`UNKNOWN`、缺项或重复项：22 项 `SUPPORTED`，45 项因 G5 尚无 animation/entity-renderer/
BE-renderer/transient/frame-environment、resolved fluid asset 与 Section AO input 而结构化
`BLOCKED(INPUT_*)`；0 项因已发布
RTRendererAPI 0.3.0 correctness capability 而阻塞。

这不等于 67 个 feature 已实现，更不等于 replacement ready。G6 不生成 texture/material/
mesh/instance/light，不调用 `SceneTransaction`，不访问 Provider 实现包、shader 或 presentation，
本门自身不推进 G7。当前累计实现已完成 G7 host asset compilation 与 G8 atomic transaction，但
`replacementReady=false`；所有 BLOCKED 与性能债务必须由后续 Gate 消费，不能静默 fallback
或绕过。

## 根因与架构

“API 通用可表达”与“当前输入链已经拥有该语义”是两个不同事实。若合并为一个布尔值，会把
CPU mesh 可表达的 pose/transient 错报为 API 缺陷，或反过来用 API 能力伪造 G5 未捕获的字段。
G6 因此使用两套独立能力矩阵：

```text
G0 RTRendererAPI 0.3.0 public capability matrix
              +
G5 immutable snapshot capability matrix
              |
              v
closed RtSemanticFeature inventory (67 fields / 10 domains)
              |
              v
SUPPORTED(mapping, granularity, cost, performanceDebtMask)
or BLOCKED(reason, still-exact generic mapping and expected cost)
              |
              v
G7 requireSupported() fail-closed guard
```

`RtSemanticFeature` 只声明字段和策略引用；通用策略在无状态 `RtSemanticPolicies` 中复用。
分类表使用 enum ordinal 定长数组，能力和债务使用 `long` bitmask；没有 Map/字符串驱动查询，
也没有把 G6 职责堆入 G1-G5 owner。fingerprint 覆盖 API version/probe/capability mask、G5 input
mask 和每条 verdict/mapping/granularity/cost/blocker/debt，用于诊断身份，不代替逐项判断。

## 正确性分类

已由 G5 输入与公开 API 支持的代表路径：

- block/fluid state、halo、seed → CPU Section mesh；positions/normals/tangents/UV/triangle material。
- fluid height/face visibility/flow/still-flowing-overlay material/tint/surface transmission/depth 分开。
- solid/cutout/translucent → `MaterialAsset` blend/alpha/transmission/IOR。
- Section light/AO/tint → Mesh vertex lightmap/color；正确性支持但属于粗粒度 mesh generation。
- entity transform/membership/bounds 与 BE membership/common state → mesh/instance 通用资产路径。
- entity/BE packed light → 0.3.0 `SceneInstance.packedLight` instance appearance 路径。

明确因输入缺失而阻塞的代表路径：

- sprite animation clock；entity pose/material/overlay；animated/global BE renderer state。
- breaking、fire、leash、name/shadow、particles、weather、moving block、border、outline、gizmo。
- frame lightmap、fog、sky/sun/moon/stars/cloud/lightning/night-vision/darkness/game time、camera medium。

这些 blocked feature 仍记录公开通用 mapping。例如 entity pose 可 CPU deform 到 `MeshAsset`，
transient 可用短生命周期 mesh/instance，camera medium 可进 `EnvironmentState.Medium`；缺的是当前
G5 owner 输入，而不是 Minecraft 专用 API 字段。`requireSupported()` 对任何 BLOCKED/UNKNOWN
抛出携带 feature/reason 的结构化异常，后续编译器不能越过门禁。

## 性能与内存

正确性 verdict 与成本完全分离。当前 58 个字段携带至少一项 performance debt，累计 178 个
field-debt occurrence，主要包括：

- Provider apply 的全场景引用遍历和 acceleration active-map 复制。
- `MeshAsset` write 无条件 BLAS build；tint/AO/Section light 不能冒充 packed-light 快路径。
- texture 只能整 generation 上传且无 sprite indirection。
- entity pose 的 CPU deform + mesh upload + BLAS。
- transient 无公开 batch；transform 会进入 TLAS update。

G6 本身是启动/审计冷路径。每次完整重新分类分配一个 67-entry report，缓存后 lookup 是 ordinal
数组读取，运行时只报告一次聚合；debug 日志才逐 feature 输出。累计最终结果：

```text
features=67 supported=22 blocked=45 blockedByApi=0 blockedByInput=45
unknown=0 missing=0 duplicate=0
highCostFeatures=43 debtFeatures=58 debtOccurrences=178
fingerprint=2353a171281a2932
evaluationsPerSecond=118492 allocatedBytesPerEvaluation=6076
lookupsPerSecond=89135298 lookupAllocatedBytes=6544 (2,000,000 lookups total)
```

机械门为完整分类至少 20,000 次/s、每次不高于 16 KiB、缓存 lookup 至少 10,000,000 次/s、
总 lookup 分配不高于 16 KiB。它只证明 G6 分类开销有界，不代表 G7 资产或 Provider GPU 性能。

## 故障、边界与可排障性

专项测试覆盖：

- API 0.3.0 public types 实例化探针和 build metadata 版本绑定；版本漂移/linkage/contract failure
  全字段 fail closed。
- 逐项移除每个 G0 correctness capability，必须增加对应 `API_*` blocker。
- 逐项移除每个已有 G5 capability，必须增加 input blocker；逐项补齐缺失 input，必须减少 blocker。
- missing/duplicate/UNKNOWN 分类、可写数组 alias、fingerprint 不确定性均失败。
- BLOCKED 不能进入后续 compiler；packed-light 不得背负 mesh/BLAS/TLAS 债务，transform/tint/
  animation/transient 必须保留各自真实债务。

排障顺序：先用 fingerprint/API probe/masks 确认评估基线，再查 feature verdict 与 blocker；若
SUPPORTED 但性能异常，按 mapping/granularity/cost/debt 定位到 texture、material、mesh、instance、
scene light 或 frame environment，而不是从 shader/Provider 内部倒推 Minecraft 语义。

## 累计 G0-G6 验收

同一最终源码执行：

```powershell
.\gradlew.bat clean check rtRendererProviderLifecycleSelfTest build --no-daemon --console=plain
```

结果：G1 `1,417,844 commands/s`；G2 `30,769,846 events/s`、allocation `0`；G3
`13,860,109 events/s`、热 allocation `80 B`、retirement allocation `0`、P95 batch
`0.2597 ms`、max `1.4303 ms`；G4 `16,618,749 events/s`、P95 `0.3372 ms`、max
`0.5745 ms`；G5 `9,722 captures/s`、`2040 B/capture`、P95 `0.25 ms`、max
`1.5336 ms`；G6 如上。Provider open/close `663.9176/49.7995 ms`，
`cleanupComplete=true`。smoke/JFR 工具回归 `44/44 PASS`。

最终候选 JAR SHA-256：`A7095B23913C46B6A7FB4BB33B89CA5602BAB0BB61451D33F267A9FA196A5E93`；
203 entries、0 duplicate entries，嵌入 `renderer-api-0.3.0.jar` 与
`renderer-core-0.3.0.jar`。

### G6 专属 Minecraft smoke

同一候选已实际运行 80 秒 Minecraft smoke：2560x1440、render distance 32、动态视角、
方块变更、1536-block residency traverse、JFR、NMT。部署前后候选哈希一致。G6 runtime
marker 机械命中，报告 `scopeVerdict=PASS`、`apiVersion=0.3.0`、`apiProbe=PASSED`、
`22 SUPPORTED / 45 BLOCKED(INPUT_*)`、`0 UNKNOWN/missing/duplicate`、`178` 项 debt，
fingerprint 为 `2353a171281a2932`。旧文档中的 `33/34` 统计漏计 resolved fluid assets、
Section AO 与部分 frame/entity 输入，现已由 G10 累计复验纠正；旧数字不得再作为 readiness 证据。

累计链在 MC-like 洪峰后收敛：G2 最终样本 `accepted=consumed=699719`，peak depth
`73552/262144`、最大 drain `1.7273 ms`，overflow/sequence/thread/external failure 全 0；
G3 最终观测 `3725 Chunk / 89400 Section / 10 entity / 763 BE`，pending/retiring/
tombstone/reclamation debt 全 0；G4 观察 58 次 block mutation，pending/content queue/
staged light/frontier/ticket 全 0；G5 固定 32 slots，live histogram 中 active
`RtSectionSnapshot=0`。这证明 G0-G6 当前 owner/分类/资源闭环没有因 G6 回退。

内存没有出现相对 G5 同负载的新上升趋势：peak working set `3610 MiB`（G5 为约
`3639 MiB`），NMT committed `2901959 KiB`（G5 为 `2955227 KiB`），Java heap committed
`2445312 KiB`。JFR active window 有 72 次 GC、总 pause `583.985 ms`、最长 `22.970 ms`，
`activeVisibleStalls=0`、`activeSlowFrameCandidates=0`、JFR data loss 0；top allocation/
execution 栈没有 MCVulkanRT G0-G6 热点。JFR SHA-256 为
`F52C1F692EAEBDDE06303D26E6147B44514BFA16D04A2D53B27736D9B37D1558`，NMT SHA-256 为
`28AACB674AEBDE775A5F0CDE59D514214780025146326A722F379FB508FC33BE`。

生产级 replacement harness 最终返回非零：该次 G6 候选中旧 RT takeover 已删除且 G7-G12 尚未实现，
因此 hook/runtime dispatch/world TLAS/shared presentation/replacement/FPS markers 缺失。
这不是 G6 scope 的分类或 owner 回退，也绝不能标成最终渲染性能 PASS。G6 专属 smoke
只关闭到当前 Gate；1000+/500 FPS、GPUScene/BLAS/TLAS/presentation 仍明确 `BLOCKED`。

## 历史阶段边界与当前状态

本报告形成时下一门严格是 G7，且当时停在 G6。当前 G7 已按 `SUPPORTED` fail-closed 消费并
把 granularity/cost/debt 带入资产 owner、queue、benchmark；G8 又将该债务带入公开 API
transaction 与实机 apply 漏斗。结果见 `G7_HOST_ASSET_COMPILATION_GATE.md` 与
`G8_SCENE_TRANSACTION_GATE.md` 与 `G10_VULKAN_PRESENTATION_GATE.md`。当前下一门是 G11；
45 个显式 input blocker 必须由 feature adapter/owner handoff 消费，不能由 presentation 绕过。
