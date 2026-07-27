# G0 引用完整性与 RTRenderer 能力门

审计日期：2026-07-27（RTRenderer 0.3.0 累计复验更新）
审计仓库：`<local-root>\code\MCVulkanRT`
审计基线提交：`917c04242cf54a3b017272934d48c134a085fa16`

## 1. 结论

`G0 correctness scope = PASS`。

运行时 JAR、完整 CFR、渲染权威文档、MCVulkanRT Maven 解析结果、RTRenderer
已发布 `0.3.0` 制品、发布 tag 与只读源码状态均已机械核对。目标语义域全部被分类为
`SUPPORTED` 或 `BLOCKED`，不存在 `UNKNOWN`。

`final performance/replacement cutover = BLOCKED`。

该阻塞不是正确性接口缺失，而是发布版 Provider 已确认存在全驻留场景引用遍历、
active map 复制和 MeshAsset write 无条件提交 BLAS build；0.3.0 的实例 packed-light
是已确认避开 mesh/BLAS/TLAS generation 的窄路径，不代表其他 shading 更新已解决。尚未运行规定规模的
MC-like 基准，因此这些结论标记为 `OBSERVED_PROVIDER` / `INFERRED_RISK`，
不得标记为 `MEASURED`。

当前 G0 已与 G1-G8 在同一解析依赖和候选源码上累计复验；它仍不授权 G9 之后的
asset/transaction/GPU/presentation 结论。

## 2. 证据标签

| 标签 | 本报告中的用途 |
|---|---|
| `VERIFIED_MC` | 由指定 JAR、CFR 文件和对应源码位置直接核对 |
| `VERIFIED_API` | 由 Gradle 实际解析的 `0.3.0` binary/module/POM 与 ABI baseline 核对 |
| `OBSERVED_PROVIDER` | 由 `v0.3.0` 发布 tag 和发布版 `renderer-core-0.3.0.jar` 核对 |
| `MEASURED` | 本轮没有性能测量 |
| `INFERRED_RISK` | 由已观察到的复杂度和更新行为推导的性能风险 |
| `BLOCKED` | 缺少性能能力、基准或后续 Gate 证据，禁止 cutover |

## 3. 来源完整性

### 3.1 Minecraft

| 项目 | 结果 |
|---|---|
| Runtime JAR | `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\26.2-RT-TEST.jar` |
| JAR SHA-256 | `40896EE9F1E2BEC3C934DAAC7E93D41E9E3D9C2F8AE0CA366D52FFBFD1AFA290` |
| 期望 SHA-256 | 与权威文档一致 |
| CFR 根目录 | `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr` |
| CFR Java 文件数 | `7055` |
| 权威文档原始审计 SHA-256 | `6FA1B5D33FE0459C7543006525BBD206A8CEDCA9EA26FE8E96FF9962DF0487EF` |
| 权威文档 G0-G8 累计修订后 SHA-256 | `9167E4F8AC35864251376F2D6B6B33F50A5C2C119F3539D6C2783BFCBD6D030F` |

2026-07-27 的累计修订把 G0-G4 的原子准入、generation-safe 回收、尾延迟归因，G5 的
immutable copy、固定池/trace 内存、lease/ABA、异常释放和 runtime variant，以及 G6 的双能力
矩阵、结构化阻塞、correctness/performance-debt 正交和 capability 剥离门写回实施方法；
Minecraft/CFR 事实与 runtime JAR 未改变，RTRenderer 发布基线已明确升级为 0.3.0。原始哈希
保留用于复现最初审计输入，上表 G0-G8 哈希是本次交付的当前指南身份。

关键 CFR 事实抽查均与权威文档一致：

- `VERIFIED_MC`：`ClientLevel.hasChunk(int,int)` 直接返回 `true`，不能作为
  Chunk membership 权威。
- `VERIFIED_MC`：`ClientChunkCache` 的 loaded/empty 四组集合是双缓冲
  `LongOpenHashSet`；full refresh 会写最终 empty 状态，Chunk removal 会把全部
  Section 写入 removal empty set。
- `VERIFIED_MC`：full Chunk 内容先由 `replaceWithPacketData` 更新，光照随后
  进入 `queueLightUpdate`；`ClientLevel.update` 中才 poll 并运行 light engine。
- `VERIFIED_MC`：`LevelExtractor.sectionUpdateRenderStates` 只遍历
  `visibleSections()`。
- `VERIFIED_MC`：`RenderSection` 由 `RotatingSectionStorage` 复用，
  `setSectionNode` 与 `reset` 是光栅槽生命周期，不是世界 Section 生命周期。
- `VERIFIED_MC`：实体 membership/move/remove 由
  `TransientEntitySectionManager` tracking callbacks 拥有。
- `VERIFIED_MC`：`LevelRenderState.reset()` 证明它是单帧容器。
- `VERIFIED_MC`：`LevelChunk.replaceWithPacketData` 会先清理方块实体；
  `replaceBiomes` 是独立内容变化。
- `VERIFIED_MC`：`FluidRenderer.tesselate` 读取邻域、表面高度、面遮挡和
  `FluidState.getFlow`，流体不能退化成水/岩浆贴图布尔分支。
- `VERIFIED_MC`：`ModelManager.apply` 是模型资源 generation 边界。

### 3.2 MCVulkanRT 依赖解析

`gradlew dependencies --configuration rtRendererRuntime --refresh-dependencies` 实际解析：

```text
top.ceroxe.rt:renderer-api:0.3.0
\--- top.ceroxe.rt:renderer-core:0.3.0
     +--- it.unimi.dsi:fastutil:8.5.19
     +--- org.joml:joml:1.10.8
     \--- org.lwjgl:*:3.4.2
```

自定义嵌入配置现显式声明 Java runtime/category/library-elements attributes，防止 Gradle
选择 `apiElements` 而漏掉传递 `renderer-core`。该解析仍只证明依赖闭包存在，不证明
Minecraft observer、renderer lifecycle、scene transaction、frame submission 或
presentation owner 已实现。

当前 mapping JAR 文件名仍为
`gradle/mappings/minecraft-26.1-empty-named.jar`，内容仅有
`tiny 2 official named` namespace header，没有任何映射项。它是空 named
namespace 适配器，不是 Minecraft 26.1 行为来源。后续若引入依赖命名映射的源码，
必须在对应 Gate 重新评估；当前 G0 不从该文件提取任何 MC 事实。

### 3.3 RTRenderer 发布制品

| 制品 | SHA-256 |
|---|---|
| `renderer-api-0.3.0.jar` | `24D4AC8B1EA5871ABEE8F97141A278BE0E09CB435DF086ED43BD2EE8B79FEFBF` |
| `renderer-api-0.3.0.module` | `E6D26AEDCEA3F3A369540E7FA6E562900C3A4B845F2A24D58B7EAF91C3484EB0` |
| `renderer-core-0.3.0.jar` | `521B778C2CDB6921DE64E9F2122137F6DF28DEB1FE5500A0372A46C80232D6C6` |
| `renderer-core-0.3.0.module` | `21CD1BAF79163441B3EF9D68E059D710E62C39837ABF9EE712E97C299351B490` |
| `renderer-api-0.3.0.abi` | `03F7F0E3B2EE4C220EE44CB8AA7FE4471FD6243EBC0575F33D6972CF80BFA97A` |

只读源码仓库：

- main：`e41231dd1019e2b16f9818a0dc1ded70c729a584`
- 发布 tag `v0.3.0`：`de076802c6bfae860c80935144fede705689e4e1`
- 工作树：clean
- Java 发布基线：classfile major 65（Java 21）

`packedLight`、`lightmapCoordinates`、`MAX_LIGHT_COORDINATE` 与
`FULL_BRIGHT_PACKED_LIGHT` 已进入 0.3.0 正式 ABI；`overlayCoords` 和任意通用
per-instance payload 没有进入该版本，禁止虚构。

## 4. API 能力矩阵

| 目标能力/语义域 | 状态 | 精确结论 |
|---|---|---|
| 原子持久场景事务 | `SUPPORTED` | `SceneTransaction` 可表达 texture/material/mesh/instance/light upsert 与 removal/reset |
| 逻辑接纳 revision | `SUPPORTED` | `apply()` 返回 `acceptedSceneRevision`，仅代表逻辑接纳 |
| Frame admission | `SUPPORTED` | submit result 提供 `frameSequence` 与 `scheduledSceneRevision` |
| Rendered revision | `SUPPORTED` | `GpuFrameLease.Descriptor` 提供 `renderedSceneRevision` |
| GPU-shared Vulkan frame | `SUPPORTED` | 通过公开 `VulkanFrameInterop` 与独占 lease；必须测试实际设备能力 |
| Lease debt/health | `SUPPORTED` | `RendererHealth` 暴露 outstanding GPU frame lease 计数 |
| 方块最终几何 | `SUPPORTED` | 宿主可展开为通用 MeshAsset/MaterialAsset/TextureAsset |
| 流体表面几何和通用材质 | `SUPPORTED` | 高度、UV、flow、tint、transmission 可由宿主展开；camera medium 必须走 frame state |
| SOLID/CUTOUT/TRANSLUCENT | `SUPPORTED` | 通用 material blend/alpha/transmission 字段可表达；具体映射由 G6 验证 |
| Lightmap 与顶点颜色 | `SUPPORTED_COARSE` | MeshAsset 有 lightmap UV/vertex color，RenderFrameRequest 有 LightmapState |
| Fog/frame environment | `SUPPORTED_COARSE` | RenderFrameRequest 有 fog/lightmap/history 等帧状态；完整 MC 映射由 G6/G11 验证 |
| Texture mip chain | `SUPPORTED` | TextureAsset 接收完整 RGBA8 mip chain |
| Texture subresource/atlas region patch | `BLOCKED(API_CAPABILITY_TEXTURE_SUBRESOURCE)` | 发布版没有公开局部纹理事务 |
| Sprite animation | `SUPPORTED_COARSE` | 可重提 texture generation 或切换通用资产；无低成本专用 indirection |
| Instance transform/mask/membership | `SUPPORTED` | SceneInstance 可表达 transform、mobility、visibility mask、shadow、surface visibility |
| Instance packed light | `SUPPORTED_FINE` | 0.3.0 SceneInstance/GPUScene instance record 独立更新；appearance-only revision 保留 BLAS/TLAS |
| 通用 per-instance custom payload | `BLOCKED(API_CAPABILITY_INSTANCE_PAYLOAD)` | 除 packed light 外仍无任意 payload；其他字段可烘焙到 mesh/material/texture |
| Entity/BE CPU-expanded geometry | `SUPPORTED_COARSE` | 可生成通用 MeshAsset；CPU deform/upload/BLAS 成本未认证 |
| Skinning/pose buffer | `BLOCKED(API_CAPABILITY_SKINNING)` | 无公开骨骼/pose buffer；不阻塞 CPU 展开正确性 |
| Transient mesh/instance | `SUPPORTED_COARSE` | 可用短生命周期通用事务表达 |
| Transient/analytic batch | `BLOCKED(API_CAPABILITY_TRANSIENT_BATCH)` | 无公开高频 primitive/decal/beam batch |
| Shading-only mesh patch 不重建 BLAS | `BLOCKED(PROVIDER_MESH_WRITE_BLAS)` | 发布 Provider 对每个 mesh write 提交 triangle BLAS build |
| O(delta) 引用校验 | `BLOCKED(PROVIDER_SCENE_VALIDATION_COMPLEXITY)` | 非 reset 事务会遍历现有 materials/meshes/instances |
| O(delta) acceleration generation | `BLOCKED(PROVIDER_ACTIVE_MAP_COPY)` | 每代复制 active mesh/instance maps |
| Provider 内部 BLAS/TLAS/fence 访问 | `BLOCKED(OWNERSHIP_VIOLATION)` | 这些资源由 Provider 独占，宿主只能消费公开 diagnostics/lease |

能力矩阵无 `UNKNOWN`。带 `SUPPORTED_COARSE` 的项目允许进入 correctness-first
后续 Gate，但必须把更新粒度和成本债务带入 G6/G7/G12，不能据此宣称性能通过。

## 5. Provider 行为证据

### 5.1 全驻留引用遍历

`OBSERVED_PROVIDER`：
`PersistentSceneRegistry.validateProspectiveGeneration` 在非 reset transaction 中遍历
当前 resident materials、meshes 和 instances，再验证本次 upserts。因此高频小事务
包含 O(驻留场景) 分量。

### 5.2 Active map 复制

`OBSERVED_PROVIDER`：
`VulkanSceneAcceleration.submit` 使用
`new HashMap<>(activeMeshes)` 与 `new HashMap<>(activeInstances)` 构建候选代次，
发布时再使用 `Map.copyOf`。这形成与驻留规模相关的复制和分配压力。

### 5.3 Mesh write 与 BLAS

`OBSERVED_PROVIDER`：
`changes.meshes().writes()` 中的每个 MeshAsset write 都进入
`RtDeviceTriangleBlasBuilder.submit`。发布版没有 geometry identity 比较来证明 MeshAsset 的
light/tint/vertex-color-only write 可跳过 BLAS；SceneInstance packed-light 是单独的非 mesh 路径。

由上述事实只能推出 `INFERRED_RISK`：

- 高频小 delta 可能侵占 1-2 ms 总帧预算。
- 把 light/tint/overlay/动画烘焙进 MeshAsset 可能产生无关 BLAS rebuild。
- 大驻留场景下 apply/change planning 的尾延迟可能随 N 增长。

没有实测前，不得把这些风险写成性能失败；同样不得宣称性能可接受。

## 6. 允许与禁止

### G0 后允许

- 进入 G1，建立 renderer epoch、READY/FAILED/CLOSED 状态机。
- 建立公开 API single-writer submission lane，并与 close 串行化。
- 为后续 API conformance/MC-like 基准设计测试，但不提前声称结果。

### G0 后仍禁止

- 直接开始 Chunk/Section observer 或 registry，跳过 G1。
- 使用 `visibleSections`、`RenderSection`、单帧 RenderState 或 dirty set 作为持久 owner。
- 把 `apply()` acceptance 当 rendered/presented。
- 访问、反射或保存 Provider 内部 BLAS/TLAS/descriptor/fence/submission handle。
- 把 tag 后源码或不存在的 overlay/custom payload 当作 0.3.0 制品能力。
- 取消 vanilla compile。
- 运行 smoke 后用最终画面或 FPS 反推上游 Gate 通过。

## 7. Gate Definition of Done

| 证据类别 | G0 结果 |
|---|---|
| 契约证据 | 输入、来源、证据强度、能力状态和所有权边界已记录 |
| 机械证据 | JAR hash、CFR 存在性、依赖解析、artifact hash、源码差异均已核对 |
| 语义证据 | 关键 MC authority 链与 API/Provider 行为已从指定来源复查 |
| 异常证据 | 版本混淆、dirty source 混入、缺失 capability、结构风险误报均有硬停止规则 |
| 资源证据 | G0 不打开 renderer/lease；临时 source extraction 在验证后清理 |
| 诊断证据 | 每个结论均带来源类型；能力矩阵不存在 UNKNOWN |

固定 Gate 报告：

- scope：引用完整性、已发布 API 能力、Provider 结构行为、允许/阻塞列表
- source revision：RTRenderer `v0.3.0=de076802c6bf...`，发布能力以 Maven
  `0.3.0` resolved artifacts 与 ABI baseline 为准
- tests：SHA-256、CFR 关键源码检索、Gradle dependency resolution、发布/dirty source diff
- fault injections：发布/dirty `SceneInstance` 差异作为版本混淆负例；未知能力被禁止
- performance sample：未运行，不存在 `MEASURED` 结论
- resource debt before/after：renderer/lease/direct allocation 均为 0；临时审计文件清理后为 0
- known gaps：G9-G12 未开始；G8 已实测并确认 Provider apply/GPUScene 性能债务仍为 BLOCKED
- verdict：`PASS (G0 correctness scope)`；
  `BLOCKED (final performance/replacement cutover)`

## 8. 当前累计边界

G0-G8 已在当前工作树累计执行；下一门只能是 G9 frame admission/rendered revision，但本轮
严格停在 G8。最终 Provider/画面性能、BLAS/TLAS、frame、lease 和 presentation 仍未闭环；
G8 的实测放大与 owner 证据见 `G8_SCENE_TRANSACTION_GATE.md`。
