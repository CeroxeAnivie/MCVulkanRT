# 开发日志

本文件记录本机开发事实、测试路径、阶段验证和参考资料。README 只保留项目介绍、技术简介和公开使用入口。

## 本机测试环境

Minecraft 测试版本目录：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST
```

当前项目路径：

```text
<local-root>\code\MCVulkanRT
```

Java 25：

```text
C:\Program Files\Java\graalvm-jdk-25.0.3+9.1
```

测试产物复制目标：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar
```

## 2026-07-12 RT 接管延迟 checkpoint（未完成）

- 这不是验收通过记录。真实客户端 cold smoke 的 cross-layer flight recorder
  已确认 `loading hidden -> RT ACTIVE` 仍为 **271 ms**，不符合 loading 消失即完整
  RT 画面的目标。该运行的进程由用户关闭/自行退出；harness 没有发送终止或 kill。
- 单调时钟（相对同一 smoke 起点）：`T_loading_hidden=378 ms`、
  `T_rt_trace=638 ms`、`T_first_present=649 ms`、
  `T_first_complete_rt_frame=649 ms`、`T_rt_active=649 ms`、
  `T_stable_low_fps_sample=944 ms`。因此 `TRACE -> ACTIVE=11 ms`、
  `loading hidden -> first complete RT frame=271 ms`、
  `loading hidden -> ACTIVE=271 ms`。8-frame stable window 的
  `stableLowFps=20.4`，超过硬下限 10 FPS，但不能抵消 handoff 失败。
- 已证实的链路（不是修复假设）：Minecraft `LevelExtractor` 在约 `258 ms`
  发布首批 23 个 authoritative visible sections；bridge render thread 从约
  `272 ms` 到 `350 ms` 串行执行 `ChunkSectionExtractor.extractSections`；
  `SceneDatabase` 发布后立即 drain，约 `334 ms` 开始 CPU ticket。首批固定 8 个
  worker 随后处理这 23 个必要 section 并发生队列等待；首个 BLAS/TLAS/GPU/present
  时间不主导这次 initial delay。
- MC 源码约束：`LevelLoadingScreen.tick()` 只根据
  `LevelLoadTracker.isLevelReady()` 关闭，不等待 RT；`Level` owner-thread 与
  `PalettedContainer.acquire()` 的线程安全约束禁止把原始 world 查询直接搬到 worker。
  UE5 对照：`FRDGBuilder.QueueBufferUpload`、`GPUScene`、`RayTracingScene`
  将采集/更新与异步 GPU 提交解耦。本项目下一次修改前必须进一步把
  `ChunkSectionExtractor` 的 tint 与 sky/block light 分开计量，并以 MC-thread
  immutable snapshot + worker-only transform 的方式处理，不能通过延长 loading、
  放宽 gate 或增加 worker 数碰运气。
- 回归门禁已写入 `tools/test_run_mc_smoke.py`：smoke 解析必须拒绝任何
  complete/present/ACTIVE 晚于 `T_loading_hidden` 的 handoff；该文件还固定
  `stableLowFps > 10`、至少 8 帧，以及 MC/bridge sequence 的逐帧关联。具体把本次
  `378 -> 649 ms` 样例固定为 `T_first_presentAfterLoadingHidden=271ms`。
- 验证：`python -m unittest tools\\test_run_mc_smoke.py`，18 tests 已全过。

## 2026-07-09 当前修复记录

- 版本审计源已重新钉死为 `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\26.2-RT-TEST.jar`。本轮不再使用 Gradle 缓存、旧客户端 jar 或其它版本目录做原版光照结论。
- 只读 `javap -p -c` 对照 26.2 `net.minecraft.client.renderer.block.BlockModelLighter` / `net.minecraft.util.LightCoordsUtil` 后确认：full-cube AO 的 diagonal fallback 在四个 corner 两侧都遮挡时确实回退到 side0，这属于 26.2 bytecode 行为，不应作为本轮黑格根因强改。
- 实际修复点在 MCVulkanRT 的 baked model 链路：旧 `SectionMeshBuilder` 会用某个触发 cube face 的一套 vertex lighting 发射整块 baked model 的全部 quad，破坏火、草、植物、非完整方块和部分液体边界的 per-quad 光照/剔除。现在 `SectionMesher` 对 baked model 方块保留六个方向的光照源并记录每向 vanilla face culling 结果；`RtTextureCatalog.ModelQuad` 区分 directional `getQuads(direction)` 与 non-directional `getQuads(null)`；`SectionMeshBuilder` 按 quad 自身方向取光照，directional quad 被遮挡时跳过，unculled quad 只发射一次。
- `SceneDatabaseSelfTest` 新增两个回归：完全遮挡的 baked model 仍保留六向光照源但不可见；builder 会跳过被遮挡 directional quad，同时让 unculled quad 使用自身方向光照。
- `RtNativeGpuThroughputSelfTest` 的 measured drain 已升级为 full scene drain：压力阶段结束后必须在硬帧数内同时清空 pending frame、BLAS/TLAS/material readiness，否则继续失败。单独运行结果：`averageCompletedFps=1241.606`，`terrainMutationSections=450`，结束 readiness 为 `pendingRtSectionBuilds=0`、`builtRevision=latestRevision=707`。
- 本轮验证：`sceneDatabaseSelfTest` passed；`rtCoreSelfTest rtPresentationBridgeSelfTest compileTestJava` passed；完整 `build rtNativeExternalGate` passed。

## 参考资料

- `<local-root>\code\AgentBridge`
- `<local-root>\code\NeoLinkMC-Root\NeoLinkMC-Fabric-NeoForge`
- `<user-home>\AppData\Local\Temp\mcvulkanrt-refs\VulkanMod`
- `<user-home>\AppData\Local\Temp\mcvulkanrt-refs\sodium`
- `<user-home>\AppData\Local\Temp\mcvulkanrt-refs\Iris`

`NeoLinkMC-Fabric-NeoForge` 对 Minecraft 26.x 的 Loader-only / Java 25 / empty named mapping 处理有参考价值。

`xCollateral/VulkanMod` 对 Vulkan raster 工程组织有参考价值，特别是 device / swapchain / queue / staging upload / chunk build 调度。未发现 acceleration structure / ray tracing pipeline / SBT 路径。其许可证为 LGPL-3.0，因此只参考架构边界和公开 API 用法，不复制实现代码。

`CaffeineMC/Sodium` 对 section visibility、render list、occlusion、chunk rebuild、upload pacing 和其他 mod 兼容预期有最高参考价值。

`IrisShaders/Iris` 对 shader-pack lifecycle、gbuffer/composite/final pass、material/uniform/resource reload 和 Sodium integration 有最高参考价值。

遇到画面闪烁、黑底、隐形区块、材质错误、GPU 占用低但帧率低、或准备接管更大范围 visual output 时，必须先回顾 `docs/REFERENCE_PROJECTS.md` 和用户 tips。

## 阶段状态

已完成：

- Fabric Loader-only entrypoint。
- 26.2 runtime hook signature audit，当前目标 8/8。
- Renderer-owned scene database。
- Chunk section voxel snapshot extraction。
- Material palette/RLE encoding。
- Section-local face proxy。
- Triangle CPU staging mesh。
- Chunk unload / section removal 级联 cache invalidation。
- Scene cache budget 诊断。
- 延迟 Vulkan RT capability probe。
- RTCore capability gate。
- 独立 Vulkan instance / logical device / queue。
- VMA allocator。
- Device-address-capable bootstrap GPU buffer。
- RT command pool / one-time command submit wrapper。
- 最小 bootstrap BLAS 构建，已实际调用 `VK_KHR_acceleration_structure`。
- Section mesh apply result 携带本帧 built mesh map。
- Section BLAS cache 已接入生产 RTCore frame update 路径；真实 cached section 需要进入世界后由 chunk snapshot 触发。
- RTCore 在接收真实 mesh update 后会低频输出 `rtcore frame update accepted`，用于进入世界后的 section BLAS 验收。
- World TLAS cache 已接入生产 RTCore frame update 路径，并在 section BLAS revision 稳定后重建。
- Ray tracing pipeline、pipeline layout、descriptor set、storage image、SBT 和 `vkCmdTraceRaysKHR` 诊断 dispatch 已接入。
- `RtFrameSnapshot` readback、`RtPresentationBridge` 和 `RtScenePresentationGate` 已接入，用于区分“RTCore 正在运行”和“主世界可见替换是否安全”。
- `RtVisualOutputGate` 已接入：默认禁止不完整 RT debug frame 覆盖 vanilla 主世界；只有显式视觉实验开关才允许尝试可见替换。
- GPU-to-GPU present 已有 guarded implementation：RT output 使用双 exportable Vulkan storage image，Vulkan frame-complete semaphore 可导出为 Win32 handle，OpenGL 侧可导入 shared image/semaphore 并 blit 到 Minecraft main target。桥接端缓存两张 GL import，并对同一 shared frame 提供 cached blit 快路径。
- GPU shared ready 条件已收紧为 external memory probe 和 external semaphore probe 都成功；半残 interop 不会暴露 shared frame sequence。
- 2026-07-08 MC-outside masked-material gate 已复现并修复纯蓝 cutout 根因：section BLAS 的 opaque/alpha-cutout split 产生第二个 geometry segment，而旧 raygen 以 hit SBT stride 1 索引只有一个 hit record 的表。当前实现参考本机 UE5 RHI/VulkanRHI 的 geometry-segment / hit-record 契约，保留单 hit record 并使用 `hitSbtRecordStride = 0`，shader 仍通过 `gl_GeometryIndexEXT` 映射 face table。`rtNativeMaskedMaterialStressSelfTest` 已在 861 sections、240 sustained frames、30 dynamic bursts 下通过，最新平均完成 FPS 约 25.37；正确性 gate 通过但性能仍未达最终目标。

仍未完成：

- Frame resource model。
- Surface / swapchain / final composite 策略；当前 GPU-to-GPU 仍是 guarded present bridge，不是正式 swapchain owner。
- Temporal accumulation 和 denoising。
- 正式 world renderer contract：sky、terrain layer、transparent/fluid、entity、hand、weather、GUI 前后关系、Iris shader phases。
- Sodium-class section visibility、render list、occlusion、rebuild/upload pacing 和 chunk streaming 稳定性。
- Iris-class shader-pack GLSL compatibility / translation layer。
- 可视化进入世界后的真实 block shape、透明材质、fluid、跨 section 邻接剔除校准。
- GPU shared present 的真实客户端 FPS 验证和优化；当前 readback snapshot 只能作为诊断/回退，不应成为长期画面输出方案。

## 最新真实客户端 smoke 事实

真实客户端 smoke 已在 `26.2-RT-TEST` 观察到：

```text
present=8/8, missing=none
state=VULKAN_RT_CAPABLE
preferred=NVIDIA GeForce RTX 5080 Laptop GPU{type=discrete, api=1.4.341, as=true/true, rtp=true/true, bda=true/true, ready=true}
rtCoreState=READY_FOR_SCENE_UPDATES
nativeBackend=vulkanDevice
commandContext{commandPool=0x...}
bootstrapBuffer{buffer=0x..., allocation=0x..., size=4096, usage=0xa0022, deviceAddress=0x...}
asScratchAlign=128
bootstrapBlas{handle=0x..., type=bottomLevel, storageBytes=640, buildScratchBytes=1280, scratchAlign=128, deviceAddress=0x...}
sectionBlasCache{cachedSections=0, ...}
externalInterop{..., gpuInteropCandidate=...}
externalMemoryProbe{..., successful=...}
externalSemaphoreProbe{..., successful=...}
```

这证明当前生产路径已经完成：

- 硬件 RT capability gate。
- 独立 Vulkan logical device / queue。
- VMA allocator。
- GPU buffer device address。
- Command pool。
- Scratch alignment 查询。
- 最小 BLAS build size 查询。
- Acceleration structure 创建。
- `vkCmdBuildAccelerationStructuresKHR` 录制和提交。
- BLAS device address 查询。
- GPU-to-GPU present 路径已在代码中具备：双 output image、shared frame sequence、external memory handle export、external semaphore signal/export、OpenGL import/wait/blit、cached same-frame blit telemetry。

启动使用离线 smoke 凭据，因此 Mojang 用户属性 / Realms 请求出现 401 属于 smoke 环境认证噪声，不是 Mod 崩溃。

## 2026-07-08 外部闭环与动态删除修复记录

- Unreal 参考源只使用本机官方源码树 `D:\UnrealEngine-ue5-main`，不再使用临时 UE4 clone 或非官方镜像。当前已审计的关键契约包括 `FRayTracingGeometrySegment`、`FRayTracingShaderBindingTableInitializer.NumGeometrySegments`、`NumShaderSlotsPerGeometrySegment`、VulkanRHI hit-group indexing，以及 `RHICommitShaderBindingTable` 相关提交边界。
- Minecraft 26.2 只读反编译审计确认：`SectionRenderDispatcher.RenderSection` 会在 section mesh 编译后替换 compiled section 并通知 mesh update consumer；`BakedQuad.MaterialInfo` 携带 sprite/layer/tint/shade/lightEmission；`ModelBlockRenderer` 同时处理方向剔除 quad、非方向 quad、tint、shade 与 face visibility。因此 MC 外测试必须按 baked quad / render layer / cutout 语义构造，而不能退化成通用 RT demo。
- `rtNativeMicroSceneSelfTest` 已加入两个 MC 外动态删除 gate：跨 section 删除时，前景 section 移除后必须露出后景纹理；同 section 方块删除时，一个 section 从“前景面+后景面”替换成“仅后景面”，中心像素必须变成后景纹理。断言使用 MC 风格面朝向 shade 后的精确颜色，而不是只看 checksum。
- `RtWorldTlasCache` 已加入显式 block mutation/removal 的 force-current-revision 路径。普通 streaming 仍可被 transient-empty protection 与 rebuild coalescing 保护，但挖方块/移除 section 这种 gameplay-visible mutation 不能被空世界保护或积压合并隐藏，否则会出现“碰撞已消失但 RT 画面仍显示旧方块”的错误。
- 本轮验证未启动 Minecraft：`rtCoreSelfTest`、`rtNativeMicroSceneSelfTest`、`rtNativeMaskedMaterialStressSelfTest`、`rtNativeStressSceneSelfTest` 与 `check` 均已在 GraalVM Java 25 / offline Gradle 下通过。关键外部指标：micro dynamic deletion 的中心像素分别从 `0xff2222b5` 变为 `0xff51a11b`、从 `0xff2228bc` 变为 `0xffbc9428`；masked stress 为 861 sections / 240 sustained frames / 30 dynamic bursts / averageCompletedFps≈25.37；stress scene 为 768 sections / 420 sustained frames / 35 dynamic bursts / averageCompletedFps≈33.41。

## 2026-07-08 Shared Frame 与 MC 语义补强

- 参考本机 UE5 RHI/VulkanRHI 的工程约束，本轮没有复制 UE5 源码，而是把“completed frame 必须进入可导出的 shared GPU frame”“frame resource 不能输出病态整帧”落成 MC 外测试 gate。新增 `RtNativeStressGuards`，由 `rtNativeStressSceneSelfTest`、`rtNativeMaskedMaterialStressSelfTest` 和 `rtNativeFluidSceneSelfTest` 共用，拒绝 all-miss/sky、近乎全白、近乎全黑，以及 completed RT frame 未能导出 shared GPU frame 的情况。
- 新增 Gradle 聚合任务 `rtNativeExternalGate`。它串联 `rtNativeMicroSceneSelfTest`、`rtNativeStressSceneSelfTest`、`rtNativeMaskedMaterialStressSelfTest` 和 `rtNativeFluidSceneSelfTest`，作为后续 Minecraft 可视 smoke 前的硬件外部 gate。
- 本轮继续只读审计 `26.2-RT-TEST.jar`：`BakedQuad` = 4 positions + 4 packed UV + direction + `MaterialInfo`；`MaterialInfo` = sprite/layer/itemRenderType/tintIndex/shade/lightEmission；`ModelBlockRenderer` 区分 directional quads 与 `getQuads(null)` non-directional quads，并通过 tint source 乘色；`SectionRenderDispatcher.RenderSection` 的 mesh replacement 会触发 `onSectionMeshUpdate`；`FluidRenderer` 是独立流体路径，包含 fluid height、overlay、neighbor occlusion、light coords 和部分反向顶点输出。这些事实已同步到 `docs/AUDIT-26.2.md`。
- 新 gate 验证结果：`rtNativeStressSceneSelfTest` 通过，768 sections / 420 sustained frames / 35 dynamic bursts / averageCompletedFps≈52.61；`rtNativeMaskedMaterialStressSelfTest` 通过，861 sections / 240 sustained frames / 30 dynamic bursts / averageCompletedFps≈57.80。两个结果均未启动 Minecraft。

## 2026-07-08 External Fluid Gate

- 新增 `rtNativeFluidSceneSelfTest`，作为 fluid 可见失败类的硬件 MC 外 gate。它默认构建 703 个 section 风格 prepared mesh，并配套 `SectionVoxelSnapshot` fluid facts，覆盖 fluid/solid/cutout 混合几何、动态水面材质替换、最终 drain-to-backplate 替换、completed RT frame 的 shared GPU frame 导出，以及水面变成 miss/sky blue 的像素断言。
- `rtNativeFluidSceneSelfTest` 的 sustained 阶段允许合法异步 RT 输出显示当前或上一版水面材质，但整段运行必须观察到两种水面材质，最终排空帧必须在 probe 中心露出 backplate。这样避免把一帧内异步延迟误判为材质回归，同时继续拒绝蓝屏、白屏、黑屏、透明洞穿透错误和 frozen shared frame。
- `rtNativeMaskedMaterialStressSelfTest` 同步修正 sustained 断言：持续帧必须保持 A/B 任一合法 cutout 变体、透明洞必须露 backplate、UV 方向必须有效；最终替换仍按精确目标断言。
- 最新 `rtNativeExternalGate` 已包含 fluid gate 并通过，未启动 Minecraft：fluid 703 sections / 180 sustained frames / 30 dynamic bursts / averageCompletedFps≈58.45；masked 861 sections / 240 sustained frames / 30 dynamic bursts / averageCompletedFps≈59.57；stress 768 sections / 420 sustained frames / 35 dynamic bursts / averageCompletedFps≈67.12。
- `check` 已通过；`rtCoreSelfTest` 中两个 ERROR 日志来自刻意注入的 backend/update failure 测试，任务本身通过。

## 2026-07-08 Waterlogged/Fluid Split 与性能主线

- 本轮继续只读对照本机 UE5 源码 `D:\UnrealEngine-ue5-main`：重点落在 `FRayTracingShaderBindingTableInitializer`、`FRayTracingGeometrySegment`、VulkanRHI hit-group record 分配，以及 RDG `RegisterExternalTexture` / `UseExternalAccessMode` / `FRDGExternalAccessQueue` 的长期资源所有权模型。结论仍是只参考工程契约，不复制 UE5 源码。
- MC 语义根因：block model path 与 `FluidRenderer` path 是两条输入链。当前代码已把 `SectionVoxelSnapshot` 扩展为同时携带 `blockStateId` 与 `fluidBlockStateId`；`ChunkSectionExtractor` 使用 `FluidState.createLegacyBlock()` 记录 fluid material；`SectionMesher` 分别发出 block face 与 fluid face，waterlogged plant/leaf/cross-plane face 不再继承 liquid flag 或 fluid amount，纯流体也不再重复发 block face。
- MC 外重型 waterlogged preflight 已并入 `rtNativeFluidSceneSelfTest`：默认 1024 sections、65,536 waterlogged voxels，要求 plant faces 保持非 liquid，独立 fluid top faces 存在，并限制 pathological section face count。最新日志样本：`waterloggedStress{sections=1024, waterloggedVoxels=65536, plantFaces=393216, fluidTopFaces=245760, meshFaces=1785856, maxSectionFaces=1824, maxMeshFaces=1824}`。
- Shared-frame 外部门禁改为采样导出：stress / masked / fluid gate 每 N 个 completed frame 导出一次 shared GPU frame，并强制最终导出。这样保留 GPU-to-GPU 正确性覆盖，同时避免把每帧 Win32 handle export 误当成 renderer 本体 FPS。
- 最新 `rtNativeExternalGate check remapJar` 在 GraalVM Java 25 / offline Gradle 下通过，未启动 Minecraft：fluid 703 sections / 180 sustained frames / 30 dynamic bursts / averageCompletedFps≈59.63；masked 861 sections / 240 sustained frames / 30 dynamic bursts / averageCompletedFps≈57.81；stress 768 sections / 420 sustained frames / 35 dynamic bursts / averageCompletedFps≈67.08。产物为 `build/libs/MCVulkanRT-0.1.0.jar`。
- `build.gradle` 现在会把 `mcvulkanrt.*` system properties 窄范围透传给 JavaExec 自测任务，方便调高/调低外部压力参数；不会把 Gradle JVM 的全部系统属性污染进测试进程。
- 性能测量注意：默认外部 gate 内部含 6-8ms pump sleep，它是稳定性门禁，不是最大吞吐 benchmark。池化 command/fence 前，使用 `-Dmcvulkanrt.rt.stress.pumpSleepMillis=0 -Dmcvulkanrt.rt.stress.sustainedFrames=1200` 后，stress 场景约 109.38 completed FPS。这个数字说明睡眠不是唯一瓶颈；当时 frame path 仍受一帧一个临时 command/fence、diagnostic readback completion semantics、descriptor/TLAS/material churn 影响。
- 方向决策已写入 README 和 TODO：只要服务 0.1.0 明确目标，允许大架构改造。下一条主线是把正常 GPU-to-GPU presentation 的 completed-frame 语义与 sampled CPU diagnostic snapshot 解耦，向 UE5-style persistent frame resources / explicit external access ownership 收敛。

## 2026-07-08 Dynamic Scene Collector and Hook Audit

- 继续只读参考本机 UE5 源码 `D:\UnrealEngine-ue5-main`：本轮重点落在 `RayTracing.cpp` 的 `FDynamicRayTracingInstancesContext` / `FRayTracingInstanceCollector`。UE5 的关键工程点不是把动态对象塞回静态网格，而是用 frame-lifetime collector 收集可见 primitive、动态几何更新、RDG 资源和 SBT 实例，最后集中 Finish/AddInstancesToScene。
- 继续只读反编译本机 Minecraft 26.2 测试 jar：当前 jar 实际签名确认 `LevelRenderer.submitEntities` 与 `submitBlockEntities` 都接收 `SubmitNodeCollector`；`ParticleEngine.extract`、`EntityRenderDispatcher.extractEntity/submit`、`ItemEntityRenderer.extractRenderState/submit`、`BeaconRenderer.extract/submit`、`EnderDragonRenderer.extractRenderState/submitCrystalBeams`、`SkyRenderer.extractRenderState/renderSunMoonAndStars` 均存在。新增 `HookSignatureAuditSelfTest` 已在测试 classpath 上验证 `present=21/21`。
- 新增 `DynamicRenderSceneCollector`：未来 MC hook 只提交不含 MC 对象的 dynamic facts；collector 负责 stable-id 去重、positive-revision clear、按当前摄像机保留最近的 bounded GPU fast-path facts、丢弃过容量统计，以及完整 `DynamicRenderScene` 提交覆盖旧 facts 时防止下一帧 stale entity/beam 复活。
- 新增 `DynamicRenderSceneCollectorSelfTest`：默认 4096 frames / 384 facts per frame，在 MC 外高压模拟 entities、dropped items、particles、beams、celestial bodies 和 lights 的 churn，断言 revision 单调、GPU SSBO 容量不越界、过容量 clipping 被实际触发、clear 语义正确。`RendererUpdateLoopSelfTest` 也覆盖了逐条 fact -> dynamic-only frame update，以及完整场景覆盖旧 facts。
- 本轮未启动 Minecraft；已通过 `dynamicRenderSceneCollectorSelfTest`、`rendererUpdateLoopSelfTest`、`hookSignatureAuditSelfTest`。真实 MC extraction hook、实体/掉落物真实模型几何、动态 BLAS/TLAS、粒子排序、vanilla packed light/light-grid 仍未完成。

## 2026-07-08 Frame-slot Ring 与 Command/Fence Pool

- 继续只读参考本机 UE5 源码 `D:\UnrealEngine-ue5-main`，本轮重点落在 VulkanRHI 的 `FVulkanCommandBufferPool` 与 `FVulkanFenceManager`：完成的 GPU work reset 后回池复用，关闭时统一等待 queue idle 并释放 native handle。MCVulkanRT 没有复制 UE5 源码，只把生命周期纪律落到 Java/LWJGL Vulkan backend。
- `RtRayTracingPipeline` 已从单一 descriptor/double-buffered output/readback 语义推进到 bounded frame-slot ring。每个 slot 独占 descriptor set、output storage image、readback buffer、image layout 和 descriptor generation；pending queue 只持有 slot 引用。这样最新 completed shared GPU image 可以稳定对外暴露，同时下一帧写入其它 slot，CPU readback 只作为采样诊断。
- `RtCommandContext` 已从每次 async submit 都 `vkAllocateCommandBuffers` + `vkCreateFence`、完成后 free/destroy，改为 command buffer / fence pool。完成的 async submission 会 `vkResetCommandBuffer` / `vkResetFences` 后回池；summary 新增 `commandBufferPoolSize`、`commandBufferReuses`、`fencePoolSize`、`fenceReuses` 等字段。
- 外部硬件 gate 现在额外断言 command/fence 确实在 sustained load 下复用：`RtNativeStressGuards.assertCommandAndFencePoolReused` 被 stress / masked / fluid 三条重型 gate 调用，避免之后无意退回每帧创建销毁。
- 最新 `rtNativeExternalGate check remapJar` 在 GraalVM Java 25 / offline Gradle 下通过，未启动 Minecraft：fluid 703 sections / 180 sustained frames / 30 dynamic bursts / averageCompletedFps≈70.31；masked 861 sections / 240 sustained frames / 30 dynamic bursts / averageCompletedFps≈65.31；stress 768 sections / 420 sustained frames / 35 dynamic bursts / averageCompletedFps≈79.39。
- 池化后无 sleep 压测通过：`-Dmcvulkanrt.rt.stress.pumpSleepMillis=0 -Dmcvulkanrt.rt.stress.sustainedFrames=1200` 时，stress 场景 averageCompletedFps≈200.72。收益明确，但距离上千/上万还远，下一轮大头是继续拆掉每帧 fence-completion/readback-shaped completed-frame 语义，并推进真正稳态 GPU-to-GPU present。

## 2026-07-08 Non-terrain Dynamic Scene Contract

- 继续只读参考本机 UE5 源码 `D:\UnrealEngine-ue5-main`：本轮重点落在 `FPrimitiveSceneProxy::GetDynamicMeshElements`、`FMeshElementCollector`、`SceneVisibility.cpp` 的 parallel dynamic mesh gather、`VisibleDynamicPrimitivesWithSimpleLights`、`RayTracingLighting.cpp` 的 `FRayTracingLightGrid`、以及 `GPUSortManager.cpp` 的 particle sort batch/pool 逻辑。工程结论是实体、粒子、灯光、天体/天空和光束不能塞进 terrain section mesh；它们必须是独立场景流。
- 继续只读反编译本机 Minecraft 26.2 测试 jar：`LevelRenderer` 有 `addSkyPass` / `addMainPass` / `addWeatherPass` / `submitEntities` / `submitBlockEntities`，`SkyRenderer` 有 `renderSunMoonAndStars` / `renderSun` / `renderMoon` / `renderStars`，`ParticleEngine` 有 `extract`，`EntityRenderDispatcher` 有 `extractEntity` / `submit`，`ItemEntityRenderer` 有 dropped-item cluster submit，`BeaconRenderer` 和 `EnderDragonRenderer` 分别有 beam submit。这些入口确认非地形可见对象不经过 section mesh。
- 新增 `DynamicRenderScene`，作为 renderer-owned immutable handoff：覆盖 dynamic primitives、billboard particles、beams、celestial bodies 和 scene lights，并校验有限坐标、正半径/尺寸、归一化方向、非空 revision。该合同不允许 MC 对象、PoseStack、BufferSource 或 native handle 穿过边界。
- `RendererFrameUpdate` 现在区分 `hasTerrainChanges()` 与 `hasDynamicContent()`；`RendererUpdateLoop.submitDynamicScene` 可以在 frame-end drain 出 dynamic-only update，`GuardedRtCore` 分离统计 `rtDynamicFrames` / `rtDynamicElements`，`VulkanRtDeviceContext` 只在 terrain changes 时触发 section BLAS/TLAS enqueue。
- 本轮验证未启动 Minecraft：`check` 与 `rtNativeExternalGate` 均通过。`rtCoreSelfTest` 中 ERROR 日志仍是故意的 backend failure 负向测试；动态-only gate 断言 backend 能收到非地形 update 且 mesh counters 保持 0。硬件门禁结果：fluid 703 sections / averageCompletedFps≈68.08；masked 861 sections / averageCompletedFps≈67.47；micro dynamic deletion/block deletion 通过；stress 768 sections / averageCompletedFps≈76.82。
- 这不是视觉完成：下一步必须为 particles/entities/drops/beams/sky/lights 添加 MC 外高压力 visual gate，再接入具体 extraction hooks、GPU dynamic buffers、RT shaders/material mapping 和 TLAS/light-grid 更新。

## 2026-07-08 Dynamic Scene GPU SSBO and Sky Gate

- 根因：动态场景更新以前只有在 `dispatchFrameIfDue` 真正执行时才会被 RT pipeline 记住。如果 sky/entity 更新到达时 world TLAS 仍在构建，后续 empty pump frame 可能用旧的空动态状态 dispatch，miss shader 就会退回固定蓝色背景，表现成开始正常、运行一段时间后蓝屏/白屏/静止。
- 修复：`RendererFrameUpdate.hasChanges()` 现在包含 positive-revision dynamic update/clear；`VulkanRtDeviceContext.acceptFrameUpdate()` 在 ingest 阶段把 `DynamicRenderScene` 交给 `RtRayTracingPipeline.acceptDynamicSceneUpdate()`，不再等到 dispatch 阶段才捕获动态状态。positive-revision empty scene 明确表示清空保留的动态场景，普通 `DynamicRenderScene.empty()` 仍表示本帧无动态变化。
- GPU 合同：RT descriptor 新增 binding 7 作为 dynamic scene SSBO。每个 frame slot 拥有独立 `dynamicSceneBuffer`，dispatch 前把最新保留的 dynamic scene 上传到当前 slot，避免 pending RT frame 与后续 sky/entity/material 刷新互相踩踏。`bootstrap.rmiss` 已读取 binding 7：空动态状态保持原固定 miss color；有效动态状态输出 sky gradient 和最多 8 个 celestial discs。
- Telemetry：RT pipeline summary 现在记录 `dynamicSceneUploads`、`dynamicSceneRevisionChanges`、`latestDynamicSceneRevision`、`latestDynamicSceneElements`；`GuardedRtCore` 把动态 clear 也计入 dynamic frame，避免“清空场景”这种关键状态在日志里消失。
- 新 gate：新增 `RtNativeDynamicSkySceneSelfTest` 与 Gradle 任务 `rtNativeDynamicSkySceneSelfTest`，并串入 `rtNativeExternalGate`。该硬件 MC 外测试使用 tiny terrain TLAS anchor、持续 dynamic-only sky/celestial 更新、command/fence 复用、sun/moon/gradient 像素断言、checksum drift 断言、clear-scene 断言和 dynamic upload telemetry 断言。
- 验证：未启动 Minecraft。`check` 通过；`rtNativeDynamicSkySceneSelfTest` 通过，240 sustained frames / 61 dynamic updates / 238 completed frames / averageCompletedFps≈106.42 / 62 distinct checksums；`rtNativeExternalGate` 通过，dynamic sky averageCompletedFps≈106.42，fluid 703 sections / averageCompletedFps≈74.17，masked 861 sections / averageCompletedFps≈65.72，stress 768 sections / averageCompletedFps≈78.89，micro deletion/block deletion/high-res alpha 均通过。

## 2026-07-08 Dynamic Object SSBO Fast Path and Gate

- 根因：`DynamicRenderScene` 已经能把 entities/drops/particles/beams 之类非地形对象送到 RTCore 边界，但 shader 只消费 sky/celestial 数据。结果是 Java telemetry 看起来有动态内容，实际 RT frame 里 primitive、particle、beam 仍然不可见；这和 MC 中“声音/逻辑在动但画面没有实体/掉落物/粒子”的失败形态一致。
- 实现：dynamic scene SSBO 扩展为固定上限布局：counts + celestial records + primitive impostor records + billboard particle records + beam records。`bootstrap.rgen` 现在先 trace terrain，并把 closest-hit 的 `gl_HitTEXT` 放进 payload alpha；随后在同一条 camera ray 上解析 dynamic SSBO，只有 primitive/particle/beam analytic hit 比 terrain hit 更近时才覆盖像素。`bootstrap.rmiss` 继续负责 sky/celestial，`bootstrap.rchit` 只把 terrain color 和 hit distance 传回 raygen。
- 边界：这是 RT-native GPU fast path，不是 OpenGL/vanilla fallback；但也不是最终高质量实体系统。真实 MC parity 仍需要 extraction hooks、实体/掉落物/方块实体真实几何、dynamic BLAS/TLAS、atlas/material mapping 和 vanilla lighting。
- 新 gate：新增 `RtNativeDynamicObjectSceneSelfTest` 与 Gradle 任务 `rtNativeDynamicObjectSceneSelfTest`，并串入 `rtNativeExternalGate`。它在 MC 外硬件场景中验证 primitive impostor、billboard particle、beam 的可见像素、terrain-depth occlusion、持续 dynamic-only 更新、checksum drift、clear-scene 后消失、dynamic upload telemetry 和 command/fence 复用。
- 测试修正：初版 clear 断言把 terrain 默认 missing-texture 的紫黑格误判成 stale magenta beam。修正后 beam probe 改为琥珀色，并且 clear 阶段必须等待 completed snapshot sequence 推进到 clear 提交之后，避免把旧 readback 当新帧判断。
- 验证：未启动 Minecraft。`check` 通过；`rtNativeDynamicObjectSceneSelfTest` 通过，260 sustained frames / 88 dynamic updates / 259 completed frames / averageCompletedFps≈105.90 / 88 distinct checksums；最新 `rtNativeExternalGate` 通过：dynamic object averageCompletedFps≈104.35，dynamic sky≈105.57，fluid 703 sections≈68.82，masked 861 sections≈65.92，stress 768 sections≈78.71，micro dynamic deletion/block deletion/high-res alpha 均通过。

## 2026-07-08 Dynamic Primitive BLAS/TLAS and Stale Dispatch Gate

- UE5/MC 审计结论：本地 `D:\UnrealEngine-ue5-main` 的 `FDynamicRayTracingInstancesContext` / `FRayTracingInstanceCollector` / `AddInstancesToScene` 路径说明动态 primitive 应该作为帧生命周期实例进入 RT scene，而不是长期停留在 raygen analytic SSBO。当前 26.2 本地审计仍指向独立的 sky/entity/particle/beacon 等 renderer 边界，因此 MC 侧后续 hook 仍应提交 renderer-owned facts，不把 Minecraft 对象或 native handle 泄漏进 RTCore。
- 根因：dynamic BLAS clear/update 后，旧 world TLAS 仍可能作为“有用的 streaming TLAS”继续 dispatch，同一帧或随后几帧就会把已经清掉的动态实体继续画出来。这会把“模型不更新、挖掉/删除后仍显示、声音/逻辑在动但画面旧”的问题误导成材质问题。
- 实现：新增 `RtDynamicTriangleMesh` 和 `RtDynamicBlasCache`。动态 primitive facts 先转换成临时 cube triangle mesh，再异步构建 dynamic BLAS，并由 `RtWorldTlasCache` 合并 section BLAS instance 和 dynamic BLAS instance 生成统一 world TLAS/material snapshot。`RtRayTracingPipeline.packDynamicScene` 现在把 primitive SSBO count 固定为 0，避免 primitive 同时走 analytic path 和 TLAS path；particles/beams/sky 仍在 SSBO path，等待下一步真实几何/光照闭环。
- 修复：`VulkanRtDeviceContext` 在 dispatch 前新增 dynamic TLAS freshness gate：只要 `RtDynamicBlasCache.hasPendingBuild()` 为 true，或 `RtWorldTlasCache` 已绑定 dynamic revision 落后于 `RtDynamicBlasCache.revision()`，就拒绝 dispatch 新帧。summary 增加 `dynamicWorldTlasDispatchBlocks` 和 `lastDynamicWorldTlasDispatchBlockReason`，用于定位 FPS/卡顿是等待 dynamic BLAS、等待 TLAS bind，还是别的 frame slot/descriptor 原因。
- 新 gate：新增 `RtNativeDynamicBlasTlasStressSelfTest` 和 Gradle 任务 `rtNativeDynamicBlasTlasStressSelfTest`，并串入 `rtNativeExternalGate`。它默认使用 160 个动态 primitive、32 次 warm/cool replacement cycle、clear-to-terrain-only 验证、stale-color rejection、15 FPS floor、command/fence reuse 断言，以及 freshness gate telemetry 断言。测试过程中修正了两个 probe 设计问题：cool-blue 受面向光照影响需要更宽 G 通道；warm sentinel 避开 missing-texture 洋红，改用橙色。
- 验证：未启动 Minecraft。`compileJava` 通过；`compileTestJava` 通过；`rtNativeDynamicObjectSceneSelfTest` 通过，260 sustained frames / 88 dynamic updates / averageCompletedFps≈43.47；`rtNativeDynamicBlasTlasStressSelfTest` 通过，160 primitives / 32 replacement cycles / 33 dynamic updates / averageCompletedFps≈38.81；`rtNativeExternalGate` 通过，dynamic BLAS/TLAS≈36.06，dynamic object≈40.45，dynamic sky≈108.28，fluid 703 sections≈73.56，masked 861 sections≈66.09，stress 768 sections≈77.17，micro dynamic deletion/block deletion/high-res alpha 均通过。`check` 通过；`rtCoreSelfTest` 中 ERROR 日志仍是故意的 backend failure 负向测试。

## 常用验证命令

离线验证：

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
$env:JAVA_HOME = 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:GRADLE_OPTS = '-Dfile.encoding=UTF-8'
.\gradlew.bat rtCoreSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeMicroSceneSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeDynamicSkySceneSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeDynamicObjectSceneSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeDynamicBlasTlasStressSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeMaskedMaterialStressSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeFluidSceneSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeStressSceneSelfTest --no-daemon --offline --console=plain
.\gradlew.bat rtNativeExternalGate --no-daemon --offline --console=plain
.\gradlew.bat check --no-daemon --offline --console=plain
```

部署到本机测试版本：

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
Copy-Item -LiteralPath '<local-root>\code\MCVulkanRT\build\libs\MCVulkanRT-0.1.0.jar' -Destination 'D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar' -Force
```

真实客户端 smoke 只能在外部 gate 通过且用户明确允许后运行：

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
$env:JAVA_HOME = 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
python .\tools\run_mc_smoke.py --version-dir 'D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST' --java 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1\bin\java.exe' --timeout 70
```

GPU-to-GPU / FPS 验证同样只能在外部 gate 通过且用户明确允许后运行；建议先用显式 shared present，再看 telemetry：

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
$env:JAVA_HOME = 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
python .\tools\run_mc_smoke.py --version-dir 'D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST' --java 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1\bin\java.exe' --timeout 120 --max-heap 2G --enable-gpu-shared-presentation --require-gpu-shared-presentation --require-opengl-external-interop --require-runtime-dispatch
```

关注日志中的 `rt pipeline status`、`gpuSharedReady`、`sharedBlits`、`sharedCachedBlits`、`sharedImports`、`uploads`、`frameReadbacks`、`frameDispatches`、`lastAsyncLatencyMillis` 和 overlay FPS。若 shared path 生效但 FPS 仍低，先查同步/dispatch/readback，再查 shader trace workload。

`rt pipeline status` 是当前优先入口：前 8 次 frame end、周期帧、慢帧里程碑和 presentation failure 会输出同一条全链路状态，覆盖 FPS low/current/average、hardware pressure、scene/update backlog、RTCore readiness/runtime、presentation shared/cache/upload 和 frame-end stage timing。默认限频参数是 `mcvulkanrt.telemetry.pipelineStatusFrameInterval=120` 与 `mcvulkanrt.telemetry.pipelineStatusSlowFrameInterval=16`。

GraalVM Java 25 自动 smoke 默认禁用 JVMCI compiler：曾在 Mixin 初始化早期遇到 `jvmcicompiler.dll EXCEPTION_ILLEGAL_INSTRUCTION`，发生在进入本 Mod hook 前。`tools\run_mc_smoke.cmd` 默认添加 `-XX:-UseJVMCICompiler` 只影响 smoke 进程，不写入 HMCL 或项目持久配置。

## 构建与测试规则

- 本机 Gradle 构建超过 30 秒视为异常，应停止等待并检查残留 Java / Gradle 进程。
- 不要结束用户的 `WebScreenShare-2.0.1.jar` Java 进程。
- 网络代理只能作为 Agent 单次命令环境使用，不写入项目文件。
- 反编译 Minecraft 只用于只读审计和定位 hook 点，不能复制源码进仓库。

## 下一步

## 2026-07-09 Dense Cutout Geometry-Local Face Lookup

- UE5 checkpoint: UE5/VulkanRHI-style ray tracing keeps the geometry segment and shader material lookup contract explicit. The MC-compatible equivalent in MCVulkanRT is: after `SectionTriangleMesh.splitByAlphaCutout()` creates opaque and masked BLAS geometries, `gl_PrimitiveID` must be treated as geometry-local and only then offset into the reordered section material table.
- Root cause fixed: `bootstrap.rchit` and `bootstrap.rahit` previously subtracted `secondGeometryFaceOffset` from second-geometry `gl_PrimitiveID` when the primitive id was larger than the offset. Dense leaf/cocoa sections can have a short opaque prefix and many masked faces, so the second geometry selected the wrong face record. That explains leaf/cocoa/grass-derived wrong textures, hollow-looking masked blocks, and sky-blue fallthroughs.
- Implementation: both hit shaders now share a `sectionFaceIndex()` helper. Geometry 0 maps to local opaque faces. Geometry 1 maps to `secondGeometryFaceOffset + rawFaceIndex` clamped to the second segment. `RtCoreSelfTest` now includes a dense cutout split guard that demonstrates the old formula would select the wrong block state/texture record.
- External gate: `rtNativeMaskedMaterialStressSelfTest` now includes a dense canopy/cocoa probe behind a short opaque prefix, so the old formula would make the final cocoa target sample a previous cutout material or disappear. Hardware run passed on GraalVM Java 25: 861 sections, 240 sustained frames, 30 dynamic bursts, averageCompletedFps about 19.03, maxReadySnapshotLag 7.
- Controlled Minecraft smoke after the external gate: deployed `MCVulkanRT-0.1.0.jar` SHA256 `2F01D8A0B7C433F6CBD6A60326E9F60821A19B36481CE547F9E65526764944BB`. Captured fixed leaf-up15 screenshots at yaw -55, pitch 10: `mcvulkanrt-baseline-forest-leaf-up15-after-faceindex.png` and `mcvulkanrt-rt-forest-leaf-up15-after-faceindex.png`. RT screenshot was freshness-gated with `sharedSeq=210`, `expectedSeq=220`, `lag=10`, `maxLag=12`.
- Result: accepted as a real improvement for dense masked material lookup, not as final visual parity. Compared with the previous fresh-gated RT leaf image, the large wrong/internal leaf texture streaks are gone and the tree/cocoa/leaf layout is much closer to vanilla. Remaining blockers are vanilla lighting/cloud/sky parity, exact leaf density/detail/tint parity, frame pacing, fail-closed pressure, and shared-frame lag during streaming.

## 2026-07-09 Translucent Water / Cutout Split

- UE5 checkpoint: UE5 keeps opaque/masked geometry and translucent/single-layer-water-style materials in separate render/ray-tracing paths. The MC-specific equivalent is `BakedQuad.MaterialInfo.layer()` with `SOLID`, `CUTOUT`, and `TRANSLUCENT`; texture alpha alone is not a material class.
- Root cause fixed in the RT-native path: `RtTextureCatalog` no longer marks every texture with alpha below 255 as alpha-cutout. Texture records now only expose `hasTransparentTexels`; face alpha-cutout is produced only by MC `ChunkSectionLayer.CUTOUT` plus actual transparent texels. `TRANSLUCENT` water/glass layers do not enter masked any-hit.
- GPU contract fixed: `RtSceneMaterialTable` packs `textureId` in low 30 bits, face alpha-cutout in `0x40000000`, and tint in `0x80000000`. `bootstrap.rahit` now returns immediately unless the face alpha-cutout bit is present, so water textures with partial alpha cannot call `ignoreIntersectionEXT` and reveal submerged seagrass as the primary hit. `bootstrap.rchit` uses the matching 30-bit texture-id mask.
- External guard strengthened: `rtNativeFluidSceneSelfTest` now uses alpha=96 water textures and a submerged center seagrass cutout behind the water plane. The test fails if the water center becomes seagrass-green, and still checks visible water-surface cutout plants and drain-to-backplate behavior under 703 sections plus the 1024-section waterlogged preflight.
- Verification without Minecraft on GraalVM Java 25 / offline Gradle: `compileJava testClasses`, `rtTextureCatalogSelfTest`, `rtCoreSelfTest`, `rtNativeFluidSceneSelfTest`, `rtNativeMaskedMaterialStressSelfTest`, and full `rtNativeExternalGate` passed. Latest full gate included dynamic BLAS/TLAS, dynamic object, sky, fluid, masked, micro, stress, vanilla dynamic lighting, and presentation bridge gates.

## 2026-07-09 Dynamic Primitive Path Split and GPU Throughput Gate

- UE5 checkpoint: UE5 does not force every particle-like or impostor-style dynamic fact through a world TLAS rebuild. The closest local references remain the dynamic ray tracing instance collector for real geometry plus separate frame-lifetime particle/light/impostor streams. The MC-specific split is now explicit in `DynamicRenderScene.DynamicPrimitive`: `MODEL` means real TLAS geometry; `IMPOSTOR`, `BILLBOARD`, and `CROSS_PLANE` mean analytic per-frame SSBO fast path.
- Root cause fixed: `rtNativeDynamicObjectSceneSelfTest` was failing at about 12.85 completed FPS because every dynamic object revision pushed the dynamic BLAS/TLAS/material chain forward, then the stale dynamic TLAS gate correctly blocked dispatch while the bound world TLAS lagged. The gate was correct; the path selection was wrong. Particle-like object movement must not mutate world TLAS.
- Implementation: `RtDynamicTriangleMesh.fromScene()` filters to `usesTlasGeometry()` primitives only. `RtRayTracingPipeline.packDynamicScene()` packs only `usesAnalyticFastPath()` primitives into the dynamic SSBO. `RtNativeDynamicBlasTlasStressSelfTest` now uses `MODEL` primitives so it remains a real BLAS/TLAS stress gate. `RtNativeDynamicObjectSceneSelfTest` now asserts the impostor/particle/beam scene does not create dynamic TLAS instances while still uploading the dynamic SSBO and clearing visible content correctly.
- Verification without Minecraft on GraalVM Java 25 / offline Gradle: `compileJava testClasses rtCoreSelfTest` passed; `rtNativeDynamicObjectSceneSelfTest` passed at about 105 FPS with 88 dynamic updates; `rtNativeDynamicBlasTlasStressSelfTest` passed at about 37 FPS under MODEL BLAS/TLAS churn and per-frame readback; `rtNativeGpuThroughputSelfTest` passed at about 11236 FPS standalone and about 12470 FPS inside the full gate; full `rtNativeExternalGate` passed in 43 seconds. This satisfies the current external 1000+ GPU-only dispatch target, while remaining MC visual parity issues still require further MC/UE5 audit, external reproduction, and user-approved Minecraft smoke.

## 2026-07-09 Vanilla Lightmap / Quad AO RT Path

- UE5 checkpoint: the relevant engineering contract is the stable GPU scene /
  material table update path, not copying a lighting formula into a late shader
  hack. The MC-compatible implementation keeps vanilla lighting facts as
  renderer-owned section data and streams them through the same material-table
  path as texture/material metadata.
- Minecraft 26.2 audit: `BlockModelLighter` / `LightCoordsUtil` semantics were
  used as the reference for full-cube face smooth lighting: `pack(block, sky)`
  uses `block << 4 | sky << 20`; smooth blending repairs zero / sky-zero
  neighbors from center light; per-vertex AO shade is averaged before optional
  cardinal face shade from `BakedQuad.materialInfo().shade()`.
- Implementation: added `VanillaQuadLighting`, extended `SectionVoxelSnapshot`
  with vanilla shade brightness, AO-translucent and full-collision flags, and
  extended `SectionEncodedSnapshot` palette/RLE data accordingly. `SectionFace`
  and `SectionTriangleMesh` now carry four packed vertex-lighting words per
  face. `RtSceneMaterialTable` face records expanded from 8 ints / 2 `uvec4`s
  to 12 ints / 3 `uvec4`s; the third `uvec4` stores the four vertex-lighting
  words. `bootstrap.rchit` reads that third record and barycentrically
  interpolates smooth block light, smooth sky light, and AO shade.
- Test fixes made during gate hardening: `rtNativeMaskedMaterialStressSelfTest`
  now recognizes the synthetic backplate texture both as unlit direct texture
  and shaded output, while still rejecting sky-blue fallthroughs and wrong
  cutout UV/material records. `rtNativeMicroSceneSelfTest` synthetic textured
  quads now explicitly set vanilla-light-known and full-bright positive-Z
  vertex lighting so its "MC face shading" assertions remain semantically
  aligned with the new shader contract.
- New native visual guard: `RtNativeVanillaDynamicLightingSceneSelfTest`
  includes a single face with explicit left-to-right vanilla sky-light vertex
  gradient and asserts sampled luminance increases across the face. This catches
  regressions where RT falls back to face-flat lighting or loses vertex
  interpolation, the class of bug that makes block-to-block lighting look like
  hard grid steps.
- Verification on GraalVM Java 25 / offline Gradle: `build rtNativeExternalGate`
  passed after the above fixes. `rtCoreSelfTest` printed
  `MaterialStreamingStressGate fps=3721`, `VanillaLightmapParityStressGate
  fps=49066`, `VanillaQuadLightingParityStressGate fps=37941`, and
  `RtClosestHitVanillaLightingParityStressGate fps=20919`, all above the
  current 1000 FPS threshold. Hardware gates passed for micro, stress, masked,
  fluid, dynamic sky/object, dynamic BLAS/TLAS, GPU throughput, and vanilla
  dynamic lighting / per-vertex gradient.
- Controlled Minecraft smoke after the external gate: deployed
  `build\libs\MCVulkanRT-0.1.0.jar` to the `26.2-RT-TEST` mods folder and ran
  `tools\run_mc_smoke.py` with 120 second timeout, GPU shared presentation,
  runtime-dispatch, presentation, and gated-presentation requirements. The
  harness reported `all expected markers observed`; key markers included
  `nativeBackend=vulkanDevice`, `rt runtime dispatch active:`,
  `rt gpu shared presentation frame ready:`, `rt presentation frame ready:`,
  `rt render replacement frame accepted:`, and `rt presentation gated`.
  The process return code was the harness terminating Minecraft after success.

2026-07-09 controlled Minecraft smoke after external gate:

- Built and deployed `build\libs\MCVulkanRT-0.1.0.jar` to `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar`.
- Captured fixed-camera vanilla baseline and RT replacement screenshots with `tools\run_mc_smoke.py`. Sea view: `mcvulkanrt-baseline-vanilla.png` vs `mcvulkanrt-rt-replacement.png`, yaw 35, pitch 25. Forest view: `mcvulkanrt-baseline-forest.png` vs `mcvulkanrt-rt-forest.png`, yaw -55, pitch 25.
- Smoke result: not accepted. RT replacement is active, but sea-facing RT output shows flat blue water and large green underwater vegetation/cutout areas where vanilla water should mask/modulate the view. Forest-facing RT output is closer than older pure-blue failures, but foliage/cutout/translucency parity is still not complete.
- UE5 checkpoint before core fix: UE5 treats masked materials through alpha-test/any-hit style semantics and keeps translucent/single-layer-water-style material handling separate. Minecraft 26.2 exposes the same conceptual split through `BakedQuad.MaterialInfo.layer()` (`SOLID`, `CUTOUT`, `TRANSLUCENT`) and `BakedQuad.FLAG_TRANSLUCENT`.
- Current root-cause hypothesis: `RtTextureCatalog.alphaCutout()` flags any texture with alpha < 255 as alpha-cutout. That is too broad. Translucent water textures can be routed into the any-hit `ignoreIntersectionEXT` path, allowing underwater seagrass/cutout geometry to win the ray hit and producing the green carpet / missing-water look. Next work: widen material metadata to distinguish `CUTOUT` from `TRANSLUCENT`, update `rtNativeFluidSceneSelfTest` to reproduce this exact failure outside MC, then fix shaders/material table without recolor hacks.

1. 继续扩展 MC 外高压力 harness，优先覆盖长时间 shared-frame 不冻结、不白屏、不蓝屏、descriptor/TLAS/material rotation 不漂移，以及 flat/cross-plane 模型 UV 方向。
2. 对照本机 UE5 RHI/VulkanRHI 推进 frame resource model、descriptor rotation、SBT/geometry segment 契约、resource lifetime 和 pass/queue 同步闭环。
3. 继续只读反编译 Minecraft，补齐 section dirty propagation、baked quad UV orientation、render layer、fluid、entity/drop、hand/tool 和 resource reload 的外部复现样本。
4. 降低诊断 readback / logging / upload 同步成本，区分 CPU 瓶颈、GPU trace 瓶颈和 cross-API sync 瓶颈，避免把低 GPU 占用误判为显卡问题。
5. 在用户重新允许前不启动 Minecraft smoke；外部 gate 足够覆盖当前失败模式后，再进入真实客户端验证 GPU shared FPS、chunk dirty、packet replacement、unload、transparent/fluid/block shape、RT snapshot gate 和 FPS overlay 行为。
