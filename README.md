# MCVulkanRT

MCVulkanRT 是面向 Minecraft Java 26.2 的 Vulkan Ray Tracing replacement
renderer 宿主项目。当前仓库已经删除旧 Minecraft bridge 实现，按权威链 Gate
从零重建，不继承旧 bridge 的生命周期、可见性或发布假设。

## 当前状态

- 当前完成阶段：`G0 + G1 + G2 + G3 + G4 + G5 + G6 + G7 + G8 + G9 + G10 + G11`。
- G0 correctness scope：`PASS`。
- G1 renderer lifecycle/single-writer scope：`PASS`。
- G2 bounded MC authority observer scope：`PASS`。
- G3 authority registry/ABA scope：`PASS`。
- G4 content/light ticket/dependency scope：`PASS`。
- G5 immutable Section/entity/BE snapshot scope：`PASS`。
- G6 semantic expressibility/classification scope：`PASS`。
- G7 host asset compilation/ownership scope：`PASS`。
- G8 atomic SceneTransaction acceptance/ownership scope：`PASS`。
- G9 frame admission/rendered-revision/lease-causality scope：`PASS`。
- G10 Vulkan import/presentation/consumer-completion/lease-retirement scope：`PASS`。
- G11 full semantic inputs/cross-owner handoff/bounded residency scope：`PASS`。
- 最终 performance/replacement cutover：`BLOCKED`，必须由后续 Gate 和
  MC-like 实测解除。
- Provider 0.3.1 scene apply 性能：`BLOCKED`；G11 累计 smoke 中 execution P95 `3 ms`、
  最大 `153.2598 ms`，JFR 仍采到 TLAS instance materialization、
  `VulkanGpuSceneUploadPlanner`/transfer plan 大额分配，不得描述为最终全链性能优秀。
- 下一步严格是：`G12 - stress, fault injection and replacement cutover`。当前显式 semantic/
  performance blocker 让 G9/G10 正确 fail-closed，因此 HUD 的 `RT FPS` 仍为 `N/A`；这不是
  presentation ownership 或 G11 handoff 失败。
- 当前已有唯一 Fabric client entrypoint、GPU-only Renderer 生命周期和有界 Minecraft
  authority observer、final-state membership registry、ABA-safe record generation、
  generation-bound light ticket、四域 revision、exact 27-neighbor dependency stamp，以及
  bounded primitive-only immutable snapshot lease，以及逐字段 G6 mapping/granularity/cost/blocker/
  performance-debt 门禁，以及有界 G7 资源冻结、双 worker 资产编译、stable ID、completion
  validity、result lease/byte ownership，并已建立 G8 原子 transaction assembler、精确 accepted
  revision、retirement gate、bounded result ownership、异常/关闭逆序清理与零热分配只读 takeover HUD；
  G9 已加入 single-writer frame submit/poll、deferred request 保留、requested/scheduled/rendered
  revision ledger 与 exact completed-lease transfer；G10 已加入公开 Vulkan interop import、
  acquire/release semaphore、CPU-fence completion、copy/blit、surface outcome 与 exact close 守恒；
  G11 已补齐 frame environment、actor/transient owner、resource reload 原子发布、vanilla-domain
  transient Oracle、相机优先双门限 direct mesh residency 与 vacancy provenance 守恒。

完整证据和能力矩阵见
[`docs/G0_RENDER_AUTHORITY_AUDIT.md`](docs/G0_RENDER_AUTHORITY_AUDIT.md)；G1 的
生命周期、异常、资源和性能证据见
[`docs/G1_RENDERER_LIFECYCLE_GATE.md`](docs/G1_RENDERER_LIFECYCLE_GATE.md)；G2 的
observer、队列、故障注入和真实 Minecraft/JFR 证据见
[`docs/G2_MC_AUTHORITY_OBSERVER_GATE.md`](docs/G2_MC_AUTHORITY_OBSERVER_GATE.md)；G3 的
成员收敛、ABA、容量原子性和联合性能证据见
[`docs/G3_AUTHORITY_REGISTRY_ABA_GATE.md`](docs/G3_AUTHORITY_REGISTRY_ABA_GATE.md)；G4 的
light 因果链、fanout、stamp 和性能证据见
[`docs/G4_CONTENT_LIGHT_DEPENDENCY_GATE.md`](docs/G4_CONTENT_LIGHT_DEPENDENCY_GATE.md)。
G5 的 live-read 边界、不可变快照、租约/内存、故障与性能证据见
[`docs/G5_IMMUTABLE_SNAPSHOT_GATE.md`](docs/G5_IMMUTABLE_SNAPSHOT_GATE.md)。
G6 的双能力矩阵、逐字段分类、性能债务和故障/性能证据见
[`docs/G6_SEMANTIC_EXPRESSIBILITY_GATE.md`](docs/G6_SEMANTIC_EXPRESSIBILITY_GATE.md)。
G7 的资源冻结、host asset 编译、稳定 ID、内存/故障、Minecraft/JFR/NMT 证据见
[`docs/G7_HOST_ASSET_COMPILATION_GATE.md`](docs/G7_HOST_ASSET_COMPILATION_GATE.md)。G8 的
transaction 原子性、revision、HUD、retirement、性能放大与最终 smoke 证据见
[`docs/G8_SCENE_TRANSACTION_GATE.md`](docs/G8_SCENE_TRANSACTION_GATE.md)。
G9 的 frame admission、revision/lease 因果、首帧 camera 边界、性能与实机证据见
[`docs/G9_FRAME_ADMISSION_GATE.md`](docs/G9_FRAME_ADMISSION_GATE.md)。G10 的 Vulkan import、
consumer completion、presentation/retirement 守恒与累计 JFR/NMT 证据见
[`docs/G10_VULKAN_PRESENTATION_GATE.md`](docs/G10_VULKAN_PRESENTATION_GATE.md)。
G11 的全语义输入、跨 owner handoff、有界 residency、transient 根因和最终联合证据见
[`docs/G11_FULL_SEMANTIC_HANDOFF_GATE.md`](docs/G11_FULL_SEMANTIC_HANDOFF_GATE.md)。

## 权威参考

- 运行时 JAR：
  `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\26.2-RT-TEST.jar`
- 完整 CFR：
  `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr`
- 渲染权威文档：
  `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr\doc\MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`
- RTRenderer 只读参考：
  `<local-root>\code\APIs\RTRendererAPI`
- UE5 只读工程参考：
  `D:\UnrealEngine-ue5-main`

不得把 `visibleSections`、`RenderSection` 槽、单帧 RenderState、dirty set
或 `SceneTransaction.apply()` 返回值提升为它们并不拥有的世界/GPU 权威。

## 构建基础

项目使用 Gradle Wrapper：

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
.\gradlew.bat --no-daemon --console=plain build
```

当前构建验证 G0 依赖基础、G1 host lifecycle、G2 authority transport、G3
membership registry/ABA、G4 content/light/dependency、G5 immutable snapshot、G6 semantic
expressibility、G7 host asset compilation、G8 scene transaction、G9 frame coordinator、G10
Vulkan lease presenter 与 G11 semantic handoff 自测。发布
Provider 的硬件 open/close 验证需单独运行
`rtRendererProviderLifecycleSelfTest`。这些结果不能解释为 G12、Minecraft 游戏内最终
RT replacement 画面或 release 性能门已通过。

## 保留工具

`run-mc-smoke.ps1` 与 `tools/` 中的 smoke、runtime monitor、JFR/NMT 提取和分析工具
被保留，供后续 Gate 使用。G2/G3 使用其中的真实 Minecraft/JFR 观测作为直接证据，
但 observation-only 或缺少后续目标实现时仍不能证明 replacement 可用。

## Gate 顺序

```text
G0 references/capabilities
 -> G1 renderer lifecycle/single writer
 -> G2 bounded MC authority observers
 -> G3 authority registry/ABA
 -> G4 content/light/dependency revisions
 -> G5 immutable snapshots
 -> G6 semantic expressibility
 -> G7 host asset compilation
 -> G8 atomic SceneTransaction acceptance
 -> G9 frame admission/rendered revision
 -> G10 Vulkan lease presentation/retirement
 -> G11 complete semantic domains/handoffs
 -> G12 stress, fault injection and replacement cutover
```

上一 Gate 未 PASS、cleanup 未 COMPLETE 或存在 UNKNOWN 时，不得推进下一 Gate。
