# 架构设计

## 根因判断

Minecraft Java 的帧率瓶颈，不能靠“把任意 Java 代码丢给 GPU”解决。真正要害是：把动态体素世界转换成 GPU-friendly、GPU-resident、可增量更新的 scene database。

换句话说，本项目不是再做一个传统优化 Mod，而是要建立：

```text
Minecraft world state
  -> incremental extraction
  -> renderer-owned scene database
  -> Vulkan RT backend
```

## 分层

`renderer-core` 先于任何游戏兼容层成立。它是独立的 Java Vulkan RT library，拥有自己的
Vulkan instance、logical device、queue、VMA allocator、GPUScene、BLAS/TLAS、SBT、bounded
frame-slot ring 和 exported GPU image。它不引用 Minecraft/Fabric/Mojang/mixin/bridge，也不接收
host 的 `RenderTarget`、command encoder 或 swapchain。

```text
任意宿主事实
  -> immutable SceneTransaction / RenderFrameRequest
  -> renderer-api RayTracingRenderer
  -> renderer-core RayTracingBackendProvider
  -> renderer-owned GPU scene / BLAS / TLAS / RT dispatch
  -> exported GPU image + explicit sync ownership
  -> 宿主兼容层 import/composite/present
```

Minecraft/Fabric 只是未来的一个宿主。其观测、模型/材质翻译、OpenGL/Vulkan import 和 visual
takeover 都在 core 外部；不能为了缩短兼容层而把它们重新耦合进 RT device 或 pipeline。

Minecraft bridge 的 terrain 写入遵循与 core 相同的单写入规则：Mixin 只记录 CFR 已确认的
cache/compiler/invalidation 事实，`MinecraftWorldPublicationCoordinator` 将这些事实合成为带
`worldEpoch + publicationSequence` 的不可变 `RendererWorldPublication`，只有
`RendererWorldPublicationIngress` 可以把该 publication 应用于 renderer。缓存离窗后完成的
CompileTask、重复 callback 和旧 world 的异步完成都会在 publication 边界被拒绝，不能重新创建
source、BLAS、材质或 presentation 覆盖。该 coordinator 与 ingress 分别有不启动 Minecraft/Vulkan
的自检；JFR `WorldPublication` 事件仅用于把已验证的契约与运行时帧冻结关联。

`MinecraftSourceAdmissionOwner` 是 compiler/LevelExtractor 到 world publication 之间的唯一
immutable-source 所有者。它独占 block-mutation generation、packet/render refresh ticket、bounded
compiler inbox、异步 snapshot worker 以及本帧 admission ticket。它把 raster/renderer source target
与未消费的 producer refresh ticket 合成 retention target：相机移开不能取消仍有效的 block mutation，
但 ticket 被消费、world epoch reset 或 cache residency retirement 后，旧 source 不能回流。`RenderObservationRuntime`
只保留 CFR hook 适配、缺源查询和 `SectionUpdateTracker.setDirty(...)`，不得重新持有上述任一状态。
`MinecraftSourceAdmissionOwnerSelfTest` 覆盖 frustum 切换、compiler ticket 替换、reset，以及 mutation /
missing-source recovery / packet refresh 同帧竞争；`MinecraftBridgeArchitectureSelfTest` 反射禁止这些字段
回流到 runtime。

`MinecraftChunkIngressOwner` 是 cache packet 到 foreground/resident/pre-camera 三条 routing queue 的唯一
所有者，同时拥有 snapshot/background 索引和 packet generation 去重账本。`ClientChunkCache.drop` 必须以一个
`retireChunk` 事务移除该 chunk 的全部延迟 ingress 事实，不能只移除当前可见队列后让 resident、deferred 或
background 路径复活旧内容。`MinecraftChunkIngressOwnerSelfTest` 在无 Minecraft/Vulkan 的条件下验证该
retirement 闭包和 packet generation 的 fresh/duplicate 语义；架构测试同样禁止 queue/index/generation 字段
回流至 runtime。

Chunk retirement 还必须先传播到 `MinecraftSourceAdmissionOwner`，再交给
`MinecraftTerrainResidencyOwner` 发布新的 `TerrainResidencySnapshot`。该顺序会同时退休该 chunk 的
pending refresh generation、compiler inbox payload、foreground/interactive worker ticket 与 admission ticket；
不能只依赖 coordinator 在“当前不 resident”时拒绝结果，因为同坐标 chunk 重入后，未退休的旧事实会再次满足
residency 条件。source-admission 自检覆盖 drop/re-entry 后 generation 必须重新递增的反例。

```text
Fabric Loader entrypoint
  -> HookSignatureAudit
  -> RenderObservationHooks (one-hop callback facade)
  -> MinecraftWorldLifecycleOwner (world/reload/WSI lifecycle)
  -> MinecraftWorldPublicationCoordinator
  -> RendererWorldPublicationIngress
  -> RendererTelemetry
  -> Renderer scene database
  -> RendererUpdateLoop
  -> AsyncSectionBuildPipeline
  -> VulkanRtCapabilityProbe
  -> RtCore / GuardedRtCore
  -> SceneCacheBudget
  -> ChunkSectionExtractor
  -> SectionVoxelSnapshot
  -> SectionEncodedSnapshot
  -> SectionGeometryCache
  -> SectionMeshCache
  -> Vulkan RT backend
```

## 所有权规则

### FrameGraph 与资源 epoch

`RendererFrameTransactionExecutor` 是 CPU scene commit 到 RT owner 的唯一执行入口。它不模仿 UE5
的通用 RDG API，也不在 Minecraft render thread 上建立隐式任务依赖；每个 pass 的资源
合同仍由不可变 `RendererFrameUpdate` / `RendererFrameCommitPlan` 明确表达。这个边界翻译
了 UE5 GPUScene 的关键纪律：平台适配层只发布事实，持久 GPU scene 只接受版本化事务，
呈现层只能消费已经完成的 resource epoch。

```text
Minecraft observation fact
  -> RendererUpdateLoop drains immutable RendererFrameUpdate
  -> RendererFrameTransactionExecutor creates RendererFrameSubmission
  -> RendererFrameCausality(traceId, source, frame sequence)
  -> RtCore accepts or rejects the explicit submission exactly once
  -> section/entity admission -> CPU/GPU build -> BLAS -> TLAS
  -> RtCore.ScenePublicationState(resource epoch)
       publication generation + descriptor generation + world TLAS revision
  -> RT dispatch / completed shared frame / presentation
```

The causality contract is value-based, not thread-based. Production code must
never recover a trace from `ThreadLocal` state or attribute an asynchronous
completion to the frame that happened to poll it. Section revisions and section
causalities share one `PackedSectionMembership` identity through BLAS, world TLAS,
and scene publication. Dynamic assets retain their own admission identity through
queue, pending BLAS, active BLAS, dynamic TLAS, and publication generations.

`renderer.diagnostics` owns the cross-layer JFR/causality recorders. The RT layer
may publish renderer-neutral diagnostic facts, but it cannot depend on
`renderer.orchestration.takeover`; the static architecture self-test enforces the
direction. Debug queries expose observed/queued/pending/active/bound/publication
generations directly, so smoke and JFR verify ownership instead of being the only
way to infer it.

The query boundary is retained-generation aware. A section or entity may already
have left the mutable cache while an older descriptor-visible publication is still
presented; `sectionDebugState`, `entityDebugState`, and `publicationDebugState`
report that state explicitly instead of treating it as absent. `causalityTrace`
uses a bounded trace-id index and never grants access to recorder or native owner
state. Typed generation JFR traversal is guarded by the recorder enable flag, so
normal rendering does not enumerate world sections or dynamic entities for
diagnostics.

### Terrain successor work ownership

`authoritativeForegroundSectionKeys` is desired coverage, not lifecycle ownership.
Only source, queued, recording, GPU-in-flight, active, and bound stages make
`NativeTerrainOwnership.ownsSection` true. `RtSectionBlasCache` separately owns a
durable `requiredForegroundWork` ledger for authoritative members whose active BLAS
does not match the desired content revision. Every frame-budget pass re-admits a
ledger member from its immutable source mesh when bounded-queue eviction left it
without queue or async ownership. This prevents one lost foreground section from
permanently blocking an atomic world successor.

Renderer backfill may use authority identity as a fast-path only after all requested
members have real lifecycle ownership. Equal authority identity alone is never
proof of work ownership.

### Client / world / WSI lifecycle generations

Minecraft 26.2 does not route teardown back through `setLevel`: `disconnect(...)`
and `clearClientLevel(...)` assign `level = null` directly. `MinecraftMixin`
therefore maps world install, both teardown paths, and final client close onto
one `MinecraftWorldPublicationCoordinator` epoch. World install selects a new
`SectionSourcePageCache` world identity and clears only model-derived material
caches. Client-level teardown additionally replaces the complete WSI lifecycle
generation. Final client close performs the same reset and closes `RendererCore`
before Minecraft destroys its Vulkan surface/backend.

The WSI mailbox transfers a strongly typed `(lifecycleGeneration,
frameStateSequence)` token to the asynchronous present worker. A completion from
a retired generation is rejected instead of being counted in the new world's
visible frame rate. Material extractor mutable state is grouped under one
`MaterialCacheOwner`; stable copied texture slots remain catalog-owned, while
world-dependent model selections/publications are invalidated together.

`RendererFrameEndCoordinator` owns the steady-state pass order:
`telemetry -> capability handoff -> scene drain -> admission -> retention -> bounded backfill -> diagnostics`.
It never waits for CPU workers or GPU completion. Minecraft/takeover policy remains in a preallocated
callback boundary in `RendererCore`, so the coordinator adds no per-frame closure allocation.

`MinecraftResidentWindowState` owns the server-authoritative `ClientChunkCache`
center/radius facts, the last published 32-view resident-window telemetry, and
its identity-based overlap memo. `TerrainResidencyCoordinator` remains the sole
owner of loaded/resident chunk and ray-geometry membership. World reset retires
both owners, so a prior world's cache radius or resident-only count cannot
constrain or describe the next world.

`RendererBootstrapCoordinator` owns the early terrain preparation and bounded warmup pump. It can
consult Minecraft loading/frustum facts only through its policy hooks, but always drains into the
same `RendererFrameTransactionExecutor` transaction as frame-end. A committed RT front therefore returns terrain
preparation to steady-state mode instead of accidentally re-enabling bootstrap admission.

`RendererCore` is only the composition/lifecycle facade. Mutable orchestration is partitioned by
write ownership:

- `RendererCapabilityLifecycle` owns asynchronous capability enumeration and render-thread activation.
- `RendererForegroundCoordinator` owns visibility publication, retained-source pins, successor admission,
  and the bounded mesh-backfill repair ledger.
- `RendererPresentationOwnership` is the canonical world-local committed-frame identity;
  `RendererPresentationController` is its only writer and owns present/hold/fail-closed transactions.
- `RendererRuntimeDiagnostics` consumes immutable owner snapshots and owns bounded probes/log counters;
  it cannot submit scene or presentation work.
- `RendererObservationController` orders Minecraft facts but does not expose queries or mutable owners.
- `RendererFrameEndPolicy` and `RendererBootstrapPolicy` are preallocated adapters for their generic
  executors, keeping the hot path free of per-frame closures.

None of these owners may reference `RendererCore`. Dependency direction is
`RendererCore -> owner -> lower renderer service`; the static architecture test enforces the missing
back-edge and the single committed-presentation owner.

- `traceId` 是单调 transaction join key；同一更新不能由 frame-end、terrain preparation
  和 bootstrap pump 分别产生不一致的 native admission 结论。
- resource epoch 不是新的缓存或同步原语。它直接复用 RT owner 已发布的
  publication/descriptor/TLAS generation，避免诊断层从多个缓存反推 GPU 可见状态。
- `RendererDiagnosticSnapshot` 由 `RendererDiagnosticsPublisher` 在显式 render boundary 原子发布，
  并带 capture sequence/time；消费者必须把跨 capture 的差异视为时间推进，而不是同一瞬间的
  矛盾状态。`frameTransaction()` 只能说明最近一次 admission，不能替代
  `RtCore.ScenePublicationState` 或 GPU completion 的所有权。
- JFR `RendererFrameTransaction` 保留 trace、source、admission、backlog 和 resource epoch。
  smoke 分析器必须报告 trace gap、accepted/rejected 数以及 JFR data loss，缺失证据不得被
  解释为 renderer 空闲。

`PackedSectionMembership` 是公开的不可变 facade，但不再同时拥有所有内部算法。其
package-private owner 分工为 `PackedSectionCanonicalOrder`（canonical x-slice 与 SectionKey
身份复用）、`PackedSectionIndex`（固定深度 radix membership/COW page）、
`PackedSectionColumnIndex`（chunk-column COW directory）、`PackedSectionTransition`
（entered/exited/predecessor 事实）和 `PackedSectionViews`（不可变集合/map adapters）。
这些 owner 共享同一 facade publication 的 canonical identity；任何 owner 都不得复制完整
section set 或独立推断 transition。

- Minecraft hook 层只负责观察和翻译游戏状态。
- Renderer core 负责 renderer 生命周期，不直接依赖具体 hook。
- Renderer scene database 不持有 Minecraft 对象引用，只接收稳定坐标键和状态标记。
- Scene database 对后端暴露不可变 `SceneUpdateBatch`，后端只能消费 batch，不能反向持有 hook 输入集合。
- Renderer update loop 是帧末 batch 消费点；它只做失效处理、后台任务提交和已完成结果合并，不能在渲染帧内同步执行大批量 section meshing。
- Chunk section extraction 只通过 26.2 public API 扫描 `LevelChunkSection`，输出 renderer-owned `SectionVoxelSnapshot`。
- Chunk unload 只通过 26.2 public `ClientChunkCache.drop(ChunkPos)` 产生 renderer-owned removal batch，后端 cache 不从 Minecraft chunk 对象反向推断生命周期。
- Async section build pipeline 只消费不可变 `SectionVoxelSnapshot`。低优先级 worker 将 voxel/material facts 写入 worker-private `SectionFaceStaging`，`SectionMeshBuilder` 仅按 primitive face index 生成 triangle mesh；`SectionGeometrySnapshot`/`SectionFace` 只保留给诊断和测试 API，不能作为 production worker payload。renderer thread 继续用 generation 校验结果是否仍然有效。
- Material cache 将 section voxel snapshot 编码成 palette + RLE，减少后端处理的 raw 4096 数组压力。
- Geometry cache 从 encoded material 构建保守 face proxy；当前会使用同 section 内部邻居和已经可用的相邻 section snapshot 做邻接剔除，只有邻居 section 缺失时才保守视为可见。禁止回到“section 边界统一可见”的旧策略，因为它会在大量 section 边界制造假外表面并直接拖垮 RT face/BLAS/TLAS 压力。
- Mesh cache 将 face proxy 转成 section-local triangle/index CPU staging buffer。当前每个 face 独立持有四个顶点和两个三角形，牺牲顶点复用换取早期 BLAS 输入的可审计性。
- `SectionVoxelSnapshot` 同时保存 block state 与 fluid legacy block state。水草、海草、栅栏等 waterlogged block 的 block 几何不能继承 liquid flag 或 fluid material；独立 fluid 几何必须用 `FluidState.createLegacyBlock()` 的 material id 进入 RT mesh。这样 MC 的 block model path 与 `FluidRenderer` path 在 RT 输入层保持分离。
- Vanilla lighting is a renderer-owned data contract, not a closest-hit guess.
  `ChunkSectionExtractor` captures packed sky/block light, light emission,
  vanilla shade brightness, AO translucency, and full-block collision facts
  into `SectionVoxelSnapshot`. `SectionMesher` bakes Minecraft-style
  four-vertex quad lighting through `VanillaQuadLighting`, including smooth
  light repair, ambient occlusion shade averaging, face remap, and optional
  cardinal face shade. `SectionTriangleMesh`, `SectionFace`, and
  `RtSceneMaterialTable` carry all four packed vertex lighting words through to
  the GPU so `bootstrap.rchit` can barycentrically interpolate them. Do not
  reintroduce face-flat lightmap shading for terrain parity.
- The terrain face material record is currently 12 ints / 3 `uvec4`s:
  block/metadata/map/texture-info, four packed UVs, then four packed vanilla
  vertex-lighting words. Any shader, native test, or synthetic mesh that builds
  face records must use this stride. Opaque/cutout geometry split changes only
  which face index is addressed; it does not change the material record layout.
- Material / geometry / mesh cache 都消费同一个 `SceneUpdateBatch.removedSections()`，确保卸载 chunk 时三层 staging 数据同步失效。
- Scene cache budget 只做 payload 估算、峰值记录和 over-budget 诊断，不做自动 eviction。当前阶段还没有最终可视化输出，自动驱逐会把 correctness 问题藏成缺面。
- Vulkan RT capability probe 是延迟的一次性硬闸门：只创建临时 `VkInstance`，枚举 physical device extension 和 feature bit，随后立即销毁 instance。它不创建 logical device，不接管 queue/surface/swapchain，也不代表 RT renderer 已启用。
- RTCore 是 renderer backend 的窄调用边界。当前生产路径在 capability gate 通过后创建独立 Vulkan logical device / queue / VMA allocator / command/fence pool / device-address buffer / bootstrap BLAS / bootstrap TLAS / section BLAS cache / world TLAS cache，并创建 ray tracing pipeline、frame-slot descriptor/storage-image ring、SBT 和诊断 trace dispatch，再接收不可变 `RendererFrameUpdate`；它仍不拥有 Minecraft window surface、swapchain、main render target 或 final present。
- `RtResourceScope` 固定 native resource 生命周期纪律：按 retain 的逆序释放，单个 resource 关闭失败时继续释放剩余 resource，并把异常聚合抛出。当前它不创建任何 Vulkan handle。
- Vulkan backend 负责 native handle、command queue、frame resource、BLAS/TLAS 的创建与释放。`RtSectionBlasCache` 只拥有 section BLAS；`RtWorldTlasCache` 只消费 section BLAS 的不可变实例快照和 revision，并在已有 TLAS 且 BLAS backlog 未清空时延后重建，避免 chunk streaming 时每帧同步重建大型 TLAS。
- `RtRayTracingPipeline` 只拥有 ray tracing pipeline、pipeline layout、frame-slot ring、SBT、可选 readback staging 路径和 Vulkan 侧 shared image/semaphore export。每个 frame slot 独占 descriptor set、output storage image、readback buffer、image layout 和 descriptor generation；completed GPU frame 与 sampled CPU diagnostic snapshot 已拆成两个生命周期。它可以生成诊断 `RtFrameSnapshot`，也可以暴露已完成的 GPU shared frame，但不拥有 Minecraft main render target 或 final present。
- `RtPresentationBridge` 是 Minecraft render thread 上的 present 边界。CPU readback upload 只作为诊断/回退路径；GPU-to-GPU 路径必须同时满足 Vulkan external memory probe、Vulkan external semaphore probe、OpenGL external memory import、OpenGL external semaphore wait 和 visual gate。桥接端缓存 GL imported shared image，并可在同一 shared frame 被重复显示时直接 cached blit，避免重复导出/导入 handle。
- `RtVisualOutputGate` 是 RT 诊断帧与主世界视觉接管之间的硬边界。默认配置下，RTCore 可以初始化、dispatch、readback 和记录 snapshot，但不能覆盖 vanilla world view；只有显式打开实验开关并且 `RtScenePresentationGate` 判定 scene 足够完整时，才允许可见替换。
- 反编译 Minecraft 只能作为只读审计材料，不能进入项目源码。

## 26.2 已确认 Hook 面

这些来自本地 26.2 client jar 的 public signature 审计：

```text
net.minecraft.client.Minecraft.renderFrame(boolean)
net.minecraft.client.Minecraft.setLevel(ClientLevel)
net.minecraft.client.Minecraft.disconnect(Screen, boolean, boolean)
net.minecraft.client.Minecraft.clearClientLevel(Screen)
net.minecraft.client.Minecraft.close()
net.minecraft.client.renderer.GameRenderer.renderLevel(DeltaTracker)
net.minecraft.client.renderer.LevelRenderer.render(...)
net.minecraft.client.multiplayer.ClientLevel.setSectionDirtyWithNeighbors(int, int, int)
net.minecraft.client.multiplayer.ClientLevel.setSectionRangeDirty(...)
net.minecraft.client.multiplayer.ClientChunkCache.drop(ChunkPos)
net.minecraft.world.level.chunk.LevelChunk.setBlockState(...)
net.minecraft.world.level.chunk.LevelChunk.replaceWithPacketData(...)
```

这些签名已被运行时 `HookSignatureAudit` 固化为启动审计。生命周期 Mixin 只发布
world/client reset 并在最终 close 释放 renderer owner；渲染替换仍由显式 capability、scene
readiness 与 presentation gate 决定。

当前事件流：

```text
Mixin hook
  -> RenderObservationHooks
  -> RendererTelemetry
  -> SceneDatabase pending dirty chunk / section keys
  -> SceneUpdateBatch snapshot / removal / drain
  -> RendererUpdateLoop frame-end consumption
  -> AsyncSectionBuildPipeline worker
  -> SectionEncodedSnapshot palette/RLE + worker-private SectionFaceStaging + SectionTriangleMesh CPU staging
  -> RendererUpdateLoop completed generation validation
  -> Material / geometry / mesh cache prepared apply
  -> RendererFrameUpdate
  -> GuardedRtCore
  -> RtSectionBlasCache queued BLAS build
  -> RtWorldTlasCache world TLAS rebuild when section BLAS revision stabilizes
  -> RtRayTracingPipeline frame-slot dispatch / sampled RtFrameSnapshot readback or completed shared GPU image
  -> RtScenePresentationGate / RtVisualOutputGate
```

Non-terrain dynamic stream:

```text
Minecraft sky / entity / block-entity / particle / item / beam extraction
  -> renderer-owned DynamicRenderSceneCollector facts or full DynamicRenderScene snapshot
  -> RendererUpdateLoop fact/full-scene frame-end drain
  -> RendererFrameUpdate.dynamicScene
  -> GuardedRtCore dynamic telemetry
  -> VulkanRtDeviceContext ingestion-time dynamic revision retention
  -> RtDynamicBlasCache temporary primitive triangle BLAS
  -> RtWorldTlasCache combined section + dynamic world TLAS
  -> RtRayTracingPipeline per-frame-slot dynamic scene SSBO for sky / particles / beams
  -> miss shader sky / celestial sampling and raygen particle / beam fast path
  -> future real entity/drop geometry, atlas material mapping, and full light passes
```

Dynamic scene lifetime rule: `DynamicRenderScene.empty()` means "no dynamic
change in this frame", while a positive-revision empty `DynamicRenderScene`
means "clear the previously retained dynamic scene". The RT backend must remember
positive dynamic revisions when the `RendererFrameUpdate` is ingested, even if
the world TLAS is not dispatch-ready yet. Dispatch then uploads the latest
retained dynamic scene into the selected frame slot's own SSBO, so pending frames
cannot race later sky/particle/beam updates. For primitive geometry, dispatch is
also blocked while a dynamic BLAS is pending or while the bound world TLAS dynamic
revision lags behind `RtDynamicBlasCache.revision()`. Old dynamic BLASes may stay
alive for protected TLAS/frame lifetimes, but stale dynamic TLAS revisions must
not be presented as new completed frames.

Dynamic capture and material resource lifetimes are separate from both the
dynamic scene and terrain publication clocks. `CapturedModelObservationRegistry`
owns only the short producer-side stable-ID slots used while a vanilla submit
session is captured. `RendererUpdateLoop.resetWorldState()` retires that registry
before accepting the next world; a late observation from the retired registry is
rejected even when the next world reuses the same entity ID. The registry must
never return to `DynamicRenderSceneCollector`, which owns only frame collection
and renderer publication.

`VanillaModelMaterialCache` similarly owns only client-resource identity caches
for `TextureAtlasSprite` and `RenderType` resolution. It survives a normal world
transition because a dimension change does not replace client resources. A
successful resource reload and final client teardown both retire it together with
`VanillaMaterialExtractor`'s resource-derived caches. This prevents a replaced
atlas or render pass from being kept alive or resolved through an obsolete
material fact.

Dynamic extraction rule: future Minecraft mixins must not pass `Entity`,
`Particle`, `BlockEntity`, `PoseStack`, `SubmitNodeCollector`, or any native
handle across the renderer boundary. They submit MC-free dynamic facts into
`DynamicRenderSceneCollector`; the collector de-duplicates stable ids, chooses
nearest facts when the bounded GPU fast path is over capacity, emits explicit
positive-revision clears, and reports dropped counts in throttled summaries.
Complete `DynamicRenderScene` submissions remain supported for external gates
and intentionally discard older pending facts so stale entities or beams cannot
reappear one frame later.

Dynamic object rule: renderer-owned primitives are split by geometry contract.
`MODEL` primitives enter the ray tracing scene through `RtDynamicTriangleMesh`,
`RtDynamicBlasCache`, and the combined `RtWorldTlasCache` input; stale dynamic
TLAS dispatch remains fail-closed for that real geometry path. `IMPOSTOR`,
`BILLBOARD`, and `CROSS_PLANE` primitives stay in the bounded per-frame SSBO
fast path with particles, beams, sky/celestial data, and local lights. This
matches the UE5-style distinction between resident dynamic instances and
frame-stream particle/impostor data, and prevents high-frequency particle-like
motion from rebuilding the world TLAS. High-quality entities, dropped-item
clusters, block entities, hand/tool meshes, and complex beams still need
extraction hooks, real model geometry buffers, atlas/material lookup, and
vanilla lighting parity.

异常边界：

- Hook bridge 会捕获并限流记录自身异常，避免观测代码破坏 Minecraft 原始路径。
- Mixin `defaultRequire` 为 `1`，签名漂移时应尽早失败，而不是静默失效。
- Scene database 对异常巨大的 section range 不做无限展开，会标记 full resync。
- Scene database 的 pending 集合在单一 lock 下更新和 drain，避免 `copy + clear` 在并发 hook 下丢掉重复 section 更新。
- Scene database 对 chunk unload 做源头失效：清理同 chunk pending dirty keys、移除 cached section snapshots，并把 removal keys 放入 batch。unload 后迟到的 dirty / packet marker 只累计诊断计数，不重新污染 dirty set；新的 chunk snapshot 才能重新激活该 chunk。
- Section snapshot 构造时复制数组，防止后续 mutation 污染 renderer cache。
- Encoded snapshot 的数组 accessor 返回防御性 copy，避免外部 mutation 破坏 palette/RLE cache。
- Triangle mesh 的数组 accessor 返回防御性 copy；构造时验证顶点/索引/face metadata 长度一致，并拒绝越界索引。
- Cache budget 统计在 section replacement 时先扣旧值再加新值；section removal 和 full resync 会同步清零对应 cached bytes，避免重复更新造成虚高诊断。
- Async section build result 必须匹配 renderer thread 当前 generation；chunk unload、full resync 或后到的新 snapshot 都会让旧 worker 结果失效，防止过时 mesh 复活。
- RTCore 不读取 scene database 或任何 pending set；它只能消费帧末 `RendererFrameUpdate`，从数据合同上阻断 backend 反向持有 Minecraft 对象。
- `DynamicRenderScene` 是非地形流的同级合同，不允许 Minecraft `Entity`、`Particle`、`BlockEntity`、`PoseStack`、`BufferSource` 或 native handle 穿过边界。动态-only update 会让 `RendererFrameUpdate.hasChanges()` 为 true，但 `hasTerrainChanges()` 为 false，terrain BLAS/TLAS 路径不能读取 `meshResult()`。
- RTCore 小型状态与摘要类型内聚在 `RtCore` 接口内；只把具备独立生命周期责任的实现和 resource scope 作为顶层类型，避免无意义类型扩散。
- 当前默认材料分类器是保守策略：`blockStateId != 0 || fluidAmount > 0` 视为可渲染；真实透明/非整方块规则需要进入可视化 MC 后校准。

## Vulkan 发现

Minecraft 26.2 的 client jar 已经包含：

```text
com/mojang/blaze3d/vulkan/
```

已确认存在：

```text
VulkanBackend
VulkanDevice
VulkanPhysicalDevice
VulkanInstance
RenderSystem
```

但快速扫描没有发现明显的 acceleration structure 或 ray tracing pipeline 类。这说明 Mojang 当前 Vulkan 路径更像现代 raster/device abstraction，不是完整 RTX hardware RT backend。

当前代码中的 Vulkan 探测仍然是只读可见性检查：

- `VulkanBindingProbe` 只确认 LWJGL 暴露 Vulkan 1.0、`VK_KHR_acceleration_structure`、`VK_KHR_ray_tracing_pipeline` binding。
- `MinecraftVulkanBackendProbe` 只确认 Mojang Vulkan class 与 device/queue 查询 API 可见。
- `VulkanRtCapabilityProbe` 会在客户端稳定帧循环后延迟运行，只创建临时 `VkInstance` 并枚举 physical device；它不创建 logical device / queue / surface / swapchain。
- capability probe 要求 extension 与 feature bit 同时满足：`VK_KHR_acceleration_structure`、`VK_KHR_ray_tracing_pipeline`、`VK_KHR_deferred_host_operations`、`VK_KHR_pipeline_library`、buffer device address、SPIR-V 1.4、shader float controls。
- 可通过 `-Dmcvulkanrt.disableVulkanRtCapabilityProbe=true` 禁用延迟硬件 probe。

真实客户端 smoke 已确认本机 capability gate 通过：

```text
state=VULKAN_RT_CAPABLE
devices=2
preferred=NVIDIA GeForce RTX 5080 Laptop GPU{type=discrete, api=1.4.341, as=true/true, rtp=true/true, bda=true/true, ready=true}
nativeBackend=vulkanDevice, queueFamily=0, allocator=0x...
commandContext{commandPool=0x...}
bootstrapBuffer{buffer=0x..., allocation=0x..., size=4096, usage=0xa0022, deviceAddress=0x...}
asScratchAlign=128
bootstrapBlas{handle=0x..., type=bottomLevel, storageBytes=640, buildScratchBytes=1280, scratchAlign=128, deviceAddress=0x...}
bootstrapTlas{handle=0x..., type=topLevel, storageBytes=..., buildScratchBytes=..., scratchAlign=128, deviceAddress=0x...}
sectionBlasCache{cachedSections=0, ...}
worldTlasCache{hasTlas=false, ...}
rayTracingPipelineProperties{shaderGroupHandleSize=..., shaderGroupHandleAlignment=..., shaderGroupBaseAlignment=..., maxRayRecursionDepth=...}
rayTracingPipeline{pipeline=0x..., layout=0x..., groups=3, sbtBytes=..., sbtBuffer{...}}
externalInterop{..., gpuInteropCandidate=true, ...}
externalMemoryProbe{..., successful=true, ...}
externalSemaphoreProbe{..., successful=true, ...}
```

曾发现的 probe 缺陷：`VkExtensionProperties[]` 原先分配在 LWJGL `MemoryStack`，在本机驱动 extension 数量下触发 stack exhaustion。当前实现已改为显式 native buffer 并在 `finally` 中释放，避免 capability thread 异常退出后 renderer 卡在 `VULKAN_CAPABILITY_PROBE`。

当前 `VulkanRtDeviceContext` 会在 RTCore production path 中创建：

```text
VkInstance
VkDevice
VkQueue
VMA allocator
Command/fence pool
Device-address bootstrap GPU buffer
Bootstrap BLAS
Bootstrap TLAS
Section BLAS cache
World TLAS cache
Ray tracing pipeline bootstrap
Frame-slot descriptor/storage-image/readback ring / SBT
Diagnostic trace dispatch and readback snapshot
Optional Win32 external-memory image export
Optional Win32 external-semaphore frame-complete export
OpenGL import / wait / framebuffer blit on the Minecraft render thread
```

SBT contract: the current material path is descriptor-table backed, not per-segment local-root backed. Section BLASes may contain two Vulkan geometry segments (opaque faces first, alpha-cutout faces second), but raygen uses one default hit record with `hitSbtRecordStride = 0`. Any-hit and closest-hit still read `gl_GeometryIndexEXT` plus the section material table's second-geometry face offset to address the correct face records. The active Unreal reference is `D:\UnrealEngine-ue5-main`: UE5 RHI/VulkanRHI makes geometry-segment addressing explicit through `FRayTracingGeometrySegment`, `FRayTracingShaderBindingTableInitializer.NumGeometrySegments`, `NumShaderSlotsPerGeometrySegment`, and hit-group indexing mode. Use indexed hit records only when per-segment local shader binding is actually required.

Dynamic scene update contract: Minecraft section recompiles and block mutations must advance renderer-owned section meshes, section BLAS revision, world TLAS revision, and material descriptor revision as one observable chain. `RtWorldTlasCache` may coalesce normal streaming rebuilds, but explicit block mutations/removals force the current revision through transient-empty protection and streaming coalescing so a broken block cannot remain visible while gameplay collision has already changed. `rtNativeMicroSceneSelfTest` guards this outside Minecraft with both cross-section deletion and same-section block-deletion reveal assertions.

Non-terrain dynamic contract: local UE5 audit points at separate primitive/light/particle streams rather than baking everything into static terrain: `FDynamicRayTracingInstancesContext`, `FRayTracingInstanceCollector`, frame-lifetime mesh batch arrays, `FRayTracingLightGrid`, and `FGPUSortManager` are the relevant reference systems. Local Minecraft 26.2 `javap` audit confirms matching separate renderer boundaries: `LevelRenderer.submitEntities/submitBlockEntities`, `SkyRenderer.extractRenderState/renderSunMoonAndStars`, `ParticleEngine.extract`, `EntityRenderDispatcher.extractEntity/submit`, `ItemEntityRenderer.extractRenderState/submit`, `BeaconRenderer.extract/submit`, and `EnderDragonRenderer.extractRenderState/submitCrystalBeams`. The implemented baseline is now the immutable `DynamicRenderScene`, `DynamicRenderSceneCollector`, update-loop/RTCore telemetry contract, `MODEL` dynamic primitive BLAS/TLAS participation, and GPU-visible per-frame-slot dynamic scene SSBO used by miss/raygen shaders for sky/celestial sampling, impostor/billboard/cross-plane primitives, billboard particles, beams, and local lights. Actual visual parity still requires MC extraction hook implementations, real entity/drop/block-entity geometry buffers, atlas material parity, vanilla light/material mapping, and additional Minecraft smoke after external gates pass.

Vanilla dynamic material ownership is intentionally one-way. `VanillaModelMaterialResolver` converts Minecraft pipeline state into `VanillaMaterialPass`; `VanillaFeatureGeometryExtractor` converts feature submissions into immutable mesh facts; `VanillaCaptureSession` owns one owner's deduplication and pending facts; `VanillaSubmitCaptureContext` coordinates frame registration and atomic publication; `RtBlendMode`, `DynamicMeshInstance.FaceMaterial`, and `DynamicRenderLane` are renderer-owned contracts below the bridge. `RtDynamicBlasCache` consumes the precomputed instance render lane and must not inspect individual face materials to derive TLAS visibility masks.

Fluid / waterlogged contract: MC block models and `FluidRenderer` are separate renderer inputs. RT extraction therefore records `fluidBlockStateId` beside `blockStateId`, and `SectionMesher` emits block faces and fluid faces independently. Pure fluid blocks do not also emit duplicate block faces; waterlogged block faces keep their own block material with `fluidAmount=0`, while the fluid surface uses the fluid legacy block material and `FLAG_LIQUID`. `rtNativeFluidSceneSelfTest` includes a 1024-section waterlogged preflight to reject regressions where plants/leaves turn into blue liquid sheets or fluid top faces disappear.

Performance contract: command buffers and fences are now pooled and reset/reused instead of being allocated/destroyed per frame. `RtRayTracingPipeline` uses a bounded frame-slot ring so the latest completed shared GPU image can remain stable while another slot is being written. The current production path still has one queue submission/fence-completion contract per RT frame, and CPU readback remains a sampled diagnostic path. The next performance milestone is to move normal replacement rendering further toward UE5-style pass/resource ownership: persistent command recording where safe, lower-frequency or GPU-only completion signals for presentation, and readback completely outside the steady-state present loop.

这些 native handle 只由 `RtResourceScope` 管理，关闭时先等待 queue idle，再按 retain 逆序销毁 ray tracing pipeline、world TLAS cache、section BLAS cache、bootstrap TLAS、bootstrap BLAS、GPU buffer、command pool、VMA allocator、logical device 和 instance。

## Visual Output 接管原则

最近的可视化根因判断：

```text
RTCore 已经可以运行硬件 Vulkan RT
  -> 但当前 RT frame 仍是诊断输出
  -> 它缺少完整 world renderer contract
  -> 如果直接覆盖 vanilla world，会出现黑底、闪烁、切片、材质缺失或隐形区块
```

正式视觉接管必须同时满足：

- scene readiness 覆盖足够多的 section、material、face、TLAS 和 frame snapshot。
- section visibility / render list 行为达到 Sodium-class 稳定性。
- sky、terrain layer、transparent/fluid、entity、hand、weather、GUI 前后关系明确。
- Iris shader-pack phase、resource reload、composite/final pass 有清晰兼容策略。
- final composite / present 不依赖每帧 CPU readback 作为长期路径。
- GPU-to-GPU present 已经具备 guarded implementation，但只有 external memory 和 external semaphore 两半都通过、并且 visual gate 接受时，才允许替换主世界画面。

默认生产路径只允许诊断，不允许主画面替换：

```text
RtCore dispatch/readback/logging: allowed
RtPresentationBridge replacing LevelRenderer output: rejected by default
```

可见实验必须显式打开：

```text
-Dmcvulkanrt.visualOutput.experimental.enabled=true
```

这条 gate 的存在是为了阻止“不完整 debug frame 被误认为正式 renderer”。后续每次想放宽
gate，都必须回顾 `docs/REFERENCE_PROJECTS.md` 中的 VulkanMod/Sodium/Iris 参考约束。

## 长期兼容路线

Sodium / Iris 兼容不是“随手支持 shader pack”的小功能，而是单独的长期工程。最终
兼容目标是：其他 mod 和用户感知上应尽量像安装了 Sodium + Iris，同时底层使用
MCVulkanRT 的 renderer-owned scene database 与 RTX backend。

```text
只读审计 Sodium / Iris 开源代码
  -> 归纳 chunk renderer、resource reload、material/shader-pack、uniform、shadow pass、post-processing 模型
  -> 建立与 MCVulkanRT renderer-owned scene database 的等价功能矩阵
  -> 设计 Iris shader pack GLSL 转译/兼容层
  -> 将传统 shader pack 语义桥接到 RTX material、lighting、denoise 和 temporal pipeline
```

这条路线进入实现前必须先固定审计记录和兼容性测试样本，不能在未读源码的情况下把 Iris/Sodium 行为靠猜测硬编码进 RT backend。

## 下一步关键决策

后续要评估两条路线：

```text
路线 A：复用 Minecraft 26.2 的 Vulkan surface/device 生命周期
路线 B：创建完全独立的 Vulkan RT context
```

选择标准不是“哪条看起来酷”，而是：

- 能否启用 `VK_KHR_acceleration_structure`
- 能否启用 `VK_KHR_ray_tracing_pipeline`
- 对应 feature bit 是否为 true
- 能否控制 queue / synchronization / descriptor model
- 能否安全接管 present 或 final composite
- 能否在异常时完整释放 native resource
