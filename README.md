# MCVulkanRT

MCVulkanRT 是面向 Minecraft Java 26.2 的 Vulkan Ray Tracing replacement
renderer 宿主项目。当前仓库已经删除旧 Minecraft bridge 实现，按权威链 Gate
从零重建，不继承旧 bridge 的生命周期、可见性或发布假设。

## 当前状态

- 当前重新验收已闭合到 `G2`；`G3-G12` 保持冻结/未重验。
- G0 reference/artifact/public API+SPI/runtime-isolation、G1 lifecycle/single-writer 与
  G2 bounded authority observer scope：同一候选累计 `PASS`。
- 当前候选 revision：`da49bd92a7aa`；JAR SHA-256：
  `52742CFBFAE06BA4EAA10E8001C55BE3868763B23498B40EECAB3A7C317174AF`。
- RTRenderer 公开基线：Maven Central `0.5.2`；27 项能力为
  `22 SUPPORTED / 5 UNSUPPORTED / 0 UNKNOWN`，公共 Provider 为 `1/1` API-major compatible。
- 同一候选完成 `-Xmx5G`、自动 Quick Play 进世界的日志、JFR、NMT 与 class histogram
  直接审计。G2 正常关闭时 `826607/826607`、debt/failure 全为 0；G1 随后
  `READY -> CLOSED`、`cleanup=true`。G3+ runtime marker 和 retained owner 均为 0。
- G2 active drain 的定长无分配统计为 P95 `0.25 ms`、max `1.2599 ms`、second-max
  `0.3915 ms`；MCVulkanRT 未进入活动窗 JFR top allocation/execution。
- 历史 G3-G12 实现与报告仍保留，供后续逐 Gate 审查；它们不是当前 PASS 证据，不得
  拼接成 G0-G12 联合结论。
- 下一步只能是 G3 membership registry/ABA，并必须在同一新候选上累计复验 G0-G3。
- RT replacement、GPU dispatch、presentation 和最终性能仍为 `BLOCKED/NOT_REVALIDATED`。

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
[`docs/G11_FULL_SEMANTIC_HANDOFF_GATE.md`](docs/G11_FULL_SEMANTIC_HANDOFF_GATE.md)。G12 当前
API-independent host preparation、`0x31` 原子 blocker、Oracle 和联合性能审计见
[`docs/G12_API_INDEPENDENT_PREPARATION_AUDIT.md`](docs/G12_API_INDEPENDENT_PREPARATION_AUDIT.md)。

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
