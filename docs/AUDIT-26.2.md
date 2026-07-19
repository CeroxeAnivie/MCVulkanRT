# Minecraft 26.2 只读审计

审计目标：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST
```

## 已确认版本事实

- Client jar：`26.2-RT-TEST.jar`
- Fabric Loader：`0.19.3`
- 运行目录 mods 中存在：`fabric-api-0.154.0+26.2.jar`
- Version json 声明 Java runtime：Java 25
- Version json 声明了 LWJGL Vulkan / VMA library。

## 关键发现

26.2 client jar 已经包含 Mojang Vulkan classes：

```text
com/mojang/blaze3d/vulkan/
```

`javap` public API 审计确认：

```text
VulkanBackend
VulkanDevice
VulkanPhysicalDevice
VulkanInstance
RenderSystem
```

快速扫描没有发现明显的 ray tracing 或 acceleration structure 类，因此不能把它等同于硬件 RTX backend。

## 2026-07-08 渲染语义字节码审计

使用 GraalVM Java 25 对 `26.2-RT-TEST.jar` 做只读 `javap -p -c` 审计，未反编译或复制源码进仓库。与 RT 替换管线直接相关的事实：

- `BakedQuad` 是 record，包含 4 个 position、4 个 packed UV、`Direction direction` 和 `BakedQuad.MaterialInfo`。外部测试必须按 MC baked quad 顶点/UV 顺序验证，不能只测“任意两个三角形能显示”。
- `BakedQuad.MaterialInfo` 包含 `TextureAtlasSprite sprite`、`ChunkSectionLayer layer`、`RenderType itemRenderType`、`tintIndex`、`shade`、`lightEmission`；`flags()` 会把 translucent layer 和 animated sprite 编成 material flags。RT material table 必须保留 layer/cutout/translucent/tint/shade/lightEmission 语义。
- `ModelBlockRenderer.tesselateBlock` 会按 block offset 修正位置，并在 AO/flat 两条路径中分别处理 directional quads 与 non-directional quads。Directional quads 先走 `shouldRenderFace`，non-directional quads 通过 `getQuads(null)` 输出；草、十字面、可可豆这类平面/非完整方块不能被当作普通方块面推断。
- `ModelBlockRenderer.putQuadWithTint` 会在 `tintIndex != -1` 时通过 `BlockColors` / `BlockTintSource` 计算并乘到 quad instance；草叶颜色错误不能只归因于贴图，需要保留 tint source 输入。
- `SectionRenderDispatcher.RenderSection` 使用 `AtomicReference<SectionMesh>` 持有当前 mesh，`setSectionMesh` 后会触发 `onSectionMeshUpdate` consumer；RT scene 的 section mesh / BLAS / TLAS / descriptor revision 必须跟这个 replacement 语义对齐。
- `FluidRenderer` 是独立路径，不是 terrain baked quad 的子集。它计算 fluid height、overlay material、neighbor face occlusion、light coords，并在部分场景追加反向顶点；水/岩浆和液体内视野需要单独 RT-native geometry/material gate。

## 2026-07-09 BlockModelLighter / LightCoordsUtil 审计补充

用户确认的真实运行目录是：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST
```

本轮审计只使用该目录下的 `26.2-RT-TEST.jar`。任何 Gradle 缓存、旧客户端 jar 或其它版本目录都不能作为 26.2 渲染语义来源。

26.2 jar 中相关 class 为 named package：

```text
net.minecraft.client.renderer.block.BlockModelLighter
net.minecraft.client.renderer.block.BlockModelLighter$AdjacencyInfo
net.minecraft.client.renderer.block.BlockModelLighter$AmbientVertexRemap
net.minecraft.util.LightCoordsUtil
```

只读 `javap -p -c` 结论：

- `BlockModelLighter.prepareQuadAmbientOcclusion` 先通过 `prepareQuadShape` 得到 `faceCubic` / `facePartial`，full-cube face 使用 `pos.relative(face)` 作为 AO 采样基准，partial/non-cubic quad 需要额外权重。
- Full-cube AO 中，四个 diagonal corner 在相邻两侧都不透光时均回退到 side0 的 light/shade 值。这个行为反直觉，但它是 26.2 bytecode 事实；不能因为视觉怀疑就把 `VanillaQuadLighting.fullCubeFace` 改成“每个 corner 回退到对应 side”。
- `LightCoordsUtil.smoothBlend` 在 center sky/block 大于 2 时修复 0-light neighbor；neighbor 为 0 时回退 center，neighbor sky 为 0 时继承 center sky bits，随后做四样本平均并输出 smooth block/sky。
- Directional baked quads 与 non-directional baked quads 是两条原版路径：`getQuads(direction)` 必须受 vanilla face culling 约束，`getQuads(null)` 必须按自身 quad direction 光照但不能被当成任意一个 cube face 的副产品。

MCVulkanRT 对应修复：

- `SectionMesher` 对 baked model 方块保留六个方向的光照源，并为每个方向记录 face culling 是否通过。
- `RtTextureCatalog.ModelQuad` 记录 quad 是否来自 directional `getQuads(direction)`。
- `SectionMeshBuilder` 按 quad 自身 direction 选取 vertex lighting；directional quad 只有对应 face 可见时才发射，non-directional quad 只发射一次但优先使用自身 direction 的光照源。
- `SceneDatabaseSelfTest` 已加入遮挡 baked model 六向光照源和 per-quad culling/light regression。

## 2026-07-08 MC-outside fluid gate mapping

- `rtNativeFluidSceneSelfTest` now maps this audit finding into a hardware-backed external gate. It does not claim complete `FluidRenderer` parity yet; it specifically guards the visible terrain fluid surface/drain failure class before the next Minecraft smoke.
- The gate pairs prepared fluid/solid/cutout section meshes with `SectionVoxelSnapshot` fluid facts, then verifies sustained water material replacement, final drain-to-backplate replacement, non-pathological RT output, and completed-frame shared GPU export.
- Remaining Minecraft-specific fluid work: real fluid height/overlay sampling, same-fluid neighbor occlusion parity, lava material behavior, inside-fluid camera view, and composition with entities/drops/hand/weather.

## 初步 Hook 面

```text
Minecraft.renderFrame(boolean)
GameRenderer.renderLevel(DeltaTracker)
LevelRenderer.render(...)
ClientLevel.setSectionDirtyWithNeighbors(int, int, int)
ClientLevel.setSectionRangeDirty(...)
ClientChunkCache.drop(ChunkPos)
LevelChunk.setBlockState(...)
LevelChunk.replaceWithPacketData(...)
```

这些点覆盖 frame loop、level render、section dirty、chunk unload、block mutation、chunk packet data。当前新增的 `ClientChunkCache.drop(ChunkPos)` 已通过 `javap -public -s` 只读确认；运行时 `HookSignatureAudit` 现在会审计 8 个目标。

真实客户端烟测已确认当前 8 个目标全部通过运行时签名审计：

```text
present=8/8, missing=none
```

第一阶段 Mixin 已接入，但只做观测，不接管 Minecraft 原渲染路径。

## 26.2-RT-TEST 烟测记录

已将当前 Mod 产物复制到：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar
```

受控客户端烟测事实：

- Fabric Loader 识别到 `mcvulkanrt 0.1.0`。
- Mod main entrypoint 与 client entrypoint 均执行。
- `HookSignatureAudit` 通过 8/8。
- LWJGL Vulkan RT binding 可见。
- Mojang Vulkan backend class / device / queue 查询 API 可见。
- 延迟 Vulkan RT capability probe 已在帧循环稳定后完成，并进入 `VULKAN_RT_CAPABLE`。
- probe 枚举到 2 个 Vulkan physical device，首选硬件 RT 设备为 `NVIDIA GeForce RTX 5080 Laptop GPU`。
- 首选设备报告：`api=1.4.341`，`VK_KHR_acceleration_structure` extension/feature 均为 true，`VK_KHR_ray_tracing_pipeline` extension/feature 均为 true，buffer device address extension/feature 均为 true。
- RTCore production path 已在 capability gate 后创建独立 Vulkan logical device、queue、VMA allocator、command pool、device-address buffer、bootstrap BLAS 和 section BLAS cache，日志显示 `nativeBackend=vulkanDevice`、`commandContext{...}`、`bootstrapBuffer{...}`、`bootstrapBlas{...}`、`sectionBlasCache{...}`。
- 早期 smoke 当时仍未创建 surface、swapchain、descriptor pool、TLAS、SBT 或 shader pipeline；当前生产路径已经推进到 world TLAS、descriptor、SBT、storage image 和诊断 trace dispatch，但仍不拥有 Minecraft window surface、swapchain 或 final present。
- 启动使用临时离线凭据，因此 Mojang 用户属性请求返回 401；这是认证烟测环境问题，不是本 Mod 崩溃。
- 烟测停留在标题/资源加载路径，已验证 frame lifecycle hook 和 capability probe；实际世界中的 chunk dirty / packet / unload 计数仍需后续可视化进入世界验证。

烟测工具：

```text
tools\run_mc_smoke.cmd
```

该工具从 HMCL/Fabric version json 解析 classpath 与 JVM/game 参数，轮询 `latest.log` 的 8/8 hook 与 capability marker，并只终止它自己启动的 Java PID。

使用 GraalVM Java 25 做 smoke 时曾遇到一次 JVM 自身 `jvmcicompiler.dll` `EXCEPTION_ILLEGAL_INSTRUCTION`，发生在 Mixin 初始化早期、进入本 Mod hook 之前。`tools\run_mc_smoke.cmd` 默认添加 `-XX:-UseJVMCICompiler` 来稳定自动 smoke；这不改变 Java 25 运行时版本，也不写入项目或 HMCL 的持久配置。

## Chunk section extraction

已接入 `LevelChunk.replaceWithPacketData(...)` 后的 chunk section snapshot extraction：

- `ChunkSectionExtractor` 使用 26.2 public API：`LevelChunk.getSections()`、`LevelChunkSection.getBlockState(...)`、`LevelChunkSection.getFluidState(...)`。
- 每个 `SectionVoxelSnapshot` 保存 4096 个 `Block.getId(BlockState)` 结果。
- 每个 `SectionVoxelSnapshot` 保存 4096 个 fluid amount，空 fluid 记为 0。
- Snapshot 不保存 `LevelChunk`、`LevelChunkSection`、`BlockState` 或 `FluidState` 引用。
- Snapshot 会进入 `SceneUpdateBatch.sectionSnapshots()`，成为后续 mesh / BLAS 构建输入。

## Material / geometry / mesh cache

已新增静默可测的 renderer-owned cache：

- `SectionEncodedSnapshot` 将 raw section voxel 数据编码成 material palette + RLE run。
- `SectionMaterialCache` 在帧末 batch 消费时更新 encoded section cache。
- `SectionMesher` 从 encoded section 构建保守 section-local face proxy。
- `SectionGeometryCache` 保存 face proxy，并响应 full resync 清理。
- `SectionMeshBuilder` 将 face proxy 转成 section-local triangle/index buffer，每个 face 输出 4 个顶点与 2 个三角形。
- `SectionTriangleMesh` 保存 vertex positions、indices、per-face block state id、fluid amount 和 direction，并对数组 accessor 做防御性 copy。
- `SectionMeshCache` 在帧末消费 geometry batch，维护 BLAS-ready CPU staging mesh，并统计批次三角形数与估算字节数。
- Production worker extraction uses `SectionFaceStaging`: a contiguous primitive face payload consumed directly by `SectionMeshBuilder`. `SectionGeometrySnapshot` and `SectionFace` remain immutable diagnostic/test APIs and are not retained or handed off by the asynchronous CPU mesh worker.
- `ClientChunkCache.drop(ChunkPos)` 会产生 chunk unload / section removal batch；material / geometry / mesh cache 会消费同一组 removed section key 并同步删除 staging 数据。
- `SceneCacheBudget` 提供 material / geometry / mesh 的 payload budget，cache summary 会输出 cached bytes、peak bytes、budget bytes 和 over-budget 标记。
- 当前 face extraction 不做跨 section 邻接剔除，避免在没有可视化验证前错误漏面。

## 硬件快照

- CPU：Intel Core Ultra 9 275HX
- Logical processors：24
- RAM：约 32 GB
- GPU adapters：Intel Graphics、NVIDIA GeForce RTX 5080 Laptop GPU

`wmic` 对现代 GPU 的 AdapterRAM 字段会截断，不能作为真实 VRAM 依据。

## 构建性能规则

本项目后续任何 Gradle 构建超过 30 秒都视为异常，不继续盲等。

## Vulkan RT capability gate

已新增延迟 Vulkan RT capability probe 的代码路径：

- 触发点：客户端帧末观测达到 120 帧后，仅执行一次。
- 线程：最低优先级 daemon thread。
- 资源边界：只创建临时 `VkInstance`，枚举 physical device extension / feature bit 后立即销毁。
- 明确不做：capability probe 本身不创建 logical device、queue、surface、swapchain、BLAS、TLAS 或 GPU allocation；这些资源只允许在 RTCore production backend 中创建。
- 状态流：`READY_FOR_AUDIT -> VULKAN_CAPABILITY_PROBE -> VULKAN_RT_CAPABLE / DISABLED_UNSUPPORTED`。
- `VULKAN_RT_CAPABLE` 只表示硬件 capability gate 通过，不表示 RT renderer 已启用。
- 可用 `-Dmcvulkanrt.disableVulkanRtCapabilityProbe=true` 禁用延迟 probe。

真实客户端 smoke 发现过一次 probe 缺陷：`VkExtensionProperties[]` 大数组原本分配在 LWJGL `MemoryStack`，在本机驱动 extension 数量下触发 `OutOfMemoryError: Out of stack space`，导致 probe 线程异常退出。已修复为显式 native buffer 分配并在 `finally` 中释放，同时每个 physical device 使用独立小 stack frame。修复后 smoke 验证通过：

```text
deferred Vulkan RT capability probe completed: state=VULKAN_RT_CAPABLE,
vulkanRtCapability(instance=true, requestedApi=1.2.0, devices=2,
hardwareRtReady=true, preferred=NVIDIA GeForce RTX 5080 Laptop GPU{type=discrete,
api=1.4.341, as=true/true, rtp=true/true, bda=true/true, ready=true})
rtCoreState=READY_FOR_SCENE_UPDATES
nativeBackend=vulkanDevice, device=NVIDIA GeForce RTX 5080 Laptop GPU, queueFamily=0, allocator=0x...
commandContext{commandPool=0x...}
bootstrapBuffer{buffer=0x..., allocation=0x..., size=4096, usage=0xa0022, deviceAddress=0x...}
asScratchAlign=128
bootstrapBlas{handle=0x..., type=bottomLevel, storageBytes=640, buildScratchBytes=1280, scratchAlign=128, deviceAddress=0x...}
sectionBlasCache{cachedSections=0, ...}
```

## RTCore boundary

已新增 `RtCore` / `GuardedRtCore`：

- `RendererUpdateLoop` 现在返回不可变 `RendererFrameUpdate`，其中包含本帧 batch、material apply result、geometry apply result、mesh apply result。
- `GuardedRtCore` 在 `VULKAN_RT_CAPABLE` 前忽略 scene update；capability 不支持时进入 `DISABLED_UNSUPPORTED`。
- 默认测试实现不创建 Vulkan device，不分配 GPU resource；生产实现会在 capability gate 后创建 native Vulkan backend，并把进入 RTCore 边界的 mesh section、removed section 和 mesh batch bytes 记入 summary。
- `RtResourceScope` 已覆盖未来 native resource 的逆序关闭、关闭失败后继续释放、异常聚合、关闭后拒绝 retain。
- `RtCore.State` / `RtCore.Summary` 已收敛为 `RtCore` 内嵌类型，避免小型状态/摘要类型作为独立顶层文件扩散。
- 自测覆盖：capability gate 前忽略 update；unsupported capability 禁用；capable capability 后接收 mesh/removal update。

## 静默自测记录

已新增无外部测试依赖的 scene database 自测任务：

```text
gradlew.bat sceneDatabaseSelfTest --no-daemon --offline --console=plain
```

当前验证覆盖：

- pending dirty section / chunk 可以被 `SceneUpdateBatch` 原子 drain。
- 负坐标 block mutation 使用 `Math.floorDiv` 映射到正确 section。
- 小 section range 会展开，巨大 range 不展开并标记 full resync。
- 同一个 section 在 drain 后再次标记不会丢失。
- `Integer.MAX_VALUE` 边界 range 不会因为 `int` 自增溢出卡死。
- 全 int 范围不会因为 `long` 乘法溢出绕过 full resync 保护。
- chunk snapshot replacement 会把 section snapshot 放入 batch。
- chunk unload 会清理同 chunk pending dirty keys、产生 unloaded chunk / removed section batch，并避免迟到 dirty marker 重新污染已卸载 chunk。
- chunk packet replacement 的新 snapshot 会重新激活此前同帧标记 unload 的 chunk，并只保留最新 incoming section。
- `SectionVoxelSnapshot` 会复制输入数组，防止外部 mutation。
- palette/RLE 编码会区分 block state id 与 fluid amount 的组合材料。
- `SectionEncodedSnapshot` 的数组 accessor 不暴露内部数组。
- 两个相邻实体 voxel 会生成 10 个暴露面。
- 满 16x16x16 section 会生成 1536 个外表面。
- 单 voxel face proxy 会生成 24 个顶点、36 个索引、12 个三角形。
- triangle mesh accessor 不暴露内部数组。
- 六个基础朝向的首个三角形 winding 与 `FaceDirection` 外法线一致。
- mesh cache 会消费 geometry batch，并在 section removal / full resync 时清空对应数据。
- material / geometry / mesh cache 会在 chunk unload removal batch 中级联删除同一个 section。
- material / geometry / mesh cache 会跟踪 cached payload bytes；重复 replacement 不会把旧 section 字节数累计成虚高；removal / full resync 后 cached bytes 归零。
- tiny budget 自测会触发 over-budget 标记，验证预算诊断路径有效。

最新验证：

```text
compileJava: 6 秒，通过
sceneDatabaseSelfTest: 8 秒，通过
rtCoreSelfTest: 7 秒，通过
remapJar: 4 秒，通过
tools\run_mc_smoke.cmd: 通过，8/8 hook、VULKAN_RT_CAPABLE、nativeBackend=vulkanDevice、allocator=0x、commandContext、bootstrapBuffer、bootstrapBlas 与 sectionBlasCache 均观察到
```
