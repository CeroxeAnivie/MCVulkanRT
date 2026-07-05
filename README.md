# MCVulkanRT

MCVulkanRT 是面向 Minecraft Java 26.2 的实验性 Fabric 项目，长期目标是实现一个最高级别的硬件级 Vulkan Ray Tracing renderer。这个项目不追求 Sodium / Iris 兼容，不追求复用旧 OpenGL shader pipeline，核心方向是自建 renderer-owned scene database 和 Vulkan RT backend。

## 用户硬约束

- 包名必须使用 `top.ceroxe.xxx` 体系；当前包名为 `top.ceroxe.mcvulkanrt`。
- 注释、README、docs 尽量使用中文，但保留 Vulkan RT、BLAS、TLAS、shader binding table 等英文专业术语。
- 本机是高端硬件，任何项目构建超过 30 秒都视为异常。
- 所有 Gradle 验证命令必须显式设置 30 秒超时；超时后应停止等待并分析根因。
- 网络请求优先使用本机代理 `<local-proxy>`，但代理配置只能作为临时命令环境，不能写入项目文件。
- 反编译 Minecraft 只能用于只读审计和定位 hook 点，不能复制、粘贴或分发反编译源码。
- 不要修改用户的 Minecraft 安装目录，除非用户明确要求。
- 不要为了兼容 Sodium / Iris 牺牲硬件 RT 后端设计。

## 用户已提供资源

Minecraft 测试版本目录：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST
```

该目录已确认包含：

```text
26.2-RT-TEST.jar
26.2-RT-TEST.json
mods\fabric-api-0.154.0+26.2.jar
```

参考 Fabric 项目目录：

```text
<local-root>\code
```

已参考过的项目：

```text
<local-root>\code\AgentBridge
<local-root>\code\NeoLinkMC-Root\NeoLinkMC-Fabric-NeoForge
<user-home>\AppData\Local\Temp\mcvulkanrt_refs\VulkanMod
```

其中 `NeoLinkMC-Fabric-NeoForge` 对 26.2 的处理很重要：它使用 Fabric Loader-only 入口、Java 25、Fabric Loader `0.19.3`，并通过 `noIntermediateMappings()` 和空 named mapping 规避 26.x 当前 mapping 状态问题。

`xCollateral/VulkanMod` 只作为 Vulkan raster 工程参考：device / swapchain / queue / staging upload / chunk build 调度有参考价值，但没有发现 acceleration structure / ray tracing pipeline / SBT 路径；许可证为 LGPL-3.0，因此只参考架构边界和公开 API 用法，不复制实现代码。

## 当前工程状态

当前项目路径：

```text
<local-root>\code\MCVulkanRT
```

当前版本是第一阶段观测骨架：

- Fabric Loader-only entrypoint。
- 不依赖 Fabric API 生命周期事件。
- 不接管 Minecraft 原渲染路径。
- Mod bootstrap 阶段不创建 Vulkan instance / device。
- capability gate 通过后，生产 RTCore 会创建独立 Vulkan logical device、queue、VMA allocator 和第一块 device-address-capable bootstrap GPU buffer；当前仍不创建 surface、swapchain、descriptor pool、BLAS、TLAS、SBT 或 shader pipeline。
- 启动阶段只做 LWJGL Vulkan binding 与 Mojang Vulkan backend 可见性探测；硬件 RT capability probe 被延迟到客户端帧循环稳定后执行，已在真实客户端 smoke 中进入 `VULKAN_RT_CAPABLE`。
- Renderer 生命周期已有显式状态机。
- 已有 Mixin 观测配置，但只做日志、计数和 renderer-owned scene database 脏标记。
- Mixin hook 入口被限制在 frame lifecycle、level render lifecycle、section dirty、block mutation、chunk packet replacement、chunk unload。
- Scene database 不持有 Minecraft 对象，只保存 chunk / section 坐标键，并支持后端原子 drain 不可变 `SceneUpdateBatch`。
- `RendererUpdateLoop` 已接入帧末 hook，会在每帧末消费 pending scene update batch。
- `LevelChunk.replaceWithPacketData(...)` 后会提取 renderer-owned chunk section voxel snapshot：每个 section 保存 4096 个 block state id 和 fluid amount。
- `ClientChunkCache.drop(ChunkPos)` 后会产生 renderer-owned chunk unload / section removal batch，material / geometry / mesh cache 会级联删除对应 section。
- `SectionMaterialCache` 会把 raw voxel snapshot 编码成 palette + RLE 的 `SectionEncodedSnapshot`。
- `SectionGeometryCache` 会从 encoded section 构建保守 section-local face proxy，作为后续 meshlet / BLAS 输入前置层。
- `SectionMeshCache` 会把 section-local face proxy 转成 triangle/index CPU staging mesh，并保留 per-face material/direction metadata。
- `SceneCacheBudget` 已为 material / geometry / mesh cache 提供第一版 CPU staging payload budget，当前只做 cached bytes、peak bytes 和 over-budget 诊断，不做自动驱逐。
- 已实现延迟 Vulkan RT capability probe 的代码路径：客户端进入稳定帧循环 120 帧后，最低优先级 daemon 线程会创建临时 `VkInstance`、枚举 physical device extension / feature bit，然后立即销毁 instance。该 probe 不创建 logical device、queue、surface、swapchain 或 GPU allocation。
- 当前本机 probe 结果：2 个 Vulkan physical device，首选 `NVIDIA GeForce RTX 5080 Laptop GPU`，`api=1.4.341`，acceleration structure / ray tracing pipeline / buffer device address 的 extension 与 feature bit 均满足。
- capability probe 可通过 JVM 参数 `-Dmcvulkanrt.disableVulkanRtCapabilityProbe=true` 禁用。
- 已建立 `RtCore` 窄接口。capability gate 通过前 RTCore 不接收 scene update；通过后生产路径会经 `VulkanRtDeviceContext` 创建独立 Vulkan logical device / queue / VMA allocator / device-address bootstrap buffer，再接收不可变 `RendererFrameUpdate`。
- 已新增 `RtResourceScope`，固定未来 native resource 的逆序释放和异常聚合规则；`RtCore.State` / `RtCore.Summary` 内聚在接口内，避免过早增加顶层类型。

核心结构：

```text
Fabric Loader entrypoint
  -> MinecraftBridge
  -> RuntimeProbe
  -> HookSignatureAudit
  -> RendererCore
  -> RendererTelemetry
  -> SceneDatabase
  -> SceneUpdateBatch
  -> RendererUpdateLoop
  -> VulkanRtCapabilityProbe
  -> RtCore / GuardedRtCore
  -> VulkanRtDeviceContext / RtGpuBuffer
  -> SceneCacheBudget
  -> ChunkSectionExtractor
  -> SectionVoxelSnapshot
  -> SectionEncodedSnapshot
  -> SectionMaterialCache
  -> SectionGeometryCache
  -> SectionTriangleMesh
  -> SectionMeshCache
  -> RenderObservationHooks
```

## 构建验证记录

已使用 Java 25：

```text
C:\Program Files\Java\graalvm-jdk-25.0.3+9.1
```

已执行并通过：

```text
gradlew.bat compileJava --no-daemon
```

最新耗时：6 秒。

已执行并通过：

```text
gradlew.bat sceneDatabaseSelfTest --no-daemon --offline --console=plain
```

最新耗时：8 秒。

已执行并通过：

```text
gradlew.bat rtCoreSelfTest --no-daemon --offline --console=plain
```

最新耗时：7 秒。

已执行并通过：

```text
gradlew.bat remapJar --no-daemon --offline --console=plain
```

最新耗时：4 秒。

可用产物：

```text
<local-root>\code\MCVulkanRT\build\libs\MCVulkanRT-0.1.0.jar
```

已将当前产物复制到测试版本目录：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar
```

曾出现一次构建异常：`settings.gradle` 使用 `RepositoriesMode.FAIL_ON_PROJECT_REPOS` 与 Fabric Loom 注入 `LoomLocalRemappedMods` 冲突。已修复，后续不要恢复该策略。

本轮实现中还出现过一次 `sceneDatabaseSelfTest` 30 秒超时。检查后没有残留 Gradle/测试 Java 进程；直接运行自检 main class 通过，随后 Gradle wrapper 任务 12 秒通过，判断为单次 Gradle 冷启动/编译收尾被超时截断，不是测试逻辑卡死。

## 26.2 只读审计结论

`26.2-RT-TEST.jar` 已确认包含 Mojang Vulkan 类：

```text
com/mojang/blaze3d/vulkan/
```

`javap` 已确认存在：

```text
VulkanBackend
VulkanDevice
VulkanPhysicalDevice
VulkanInstance
RenderSystem
```

但快速扫描没有发现明显的 hardware ray tracing / acceleration structure 类。因此当前判断是：Minecraft 26.2 内置 Vulkan 路径更像现代 raster/device abstraction，不是 RTX hardware RT backend。

已通过 `javap` 与运行时反射审计确认的 hook 签名：

```text
net.minecraft.client.Minecraft.renderFrame(boolean)
net.minecraft.client.renderer.GameRenderer.renderLevel(DeltaTracker)
net.minecraft.client.renderer.LevelRenderer.render(...)
net.minecraft.client.multiplayer.ClientLevel.setSectionDirtyWithNeighbors(int, int, int)
net.minecraft.client.multiplayer.ClientLevel.setSectionRangeDirty(...)
net.minecraft.client.multiplayer.ClientChunkCache.drop(ChunkPos)
net.minecraft.world.level.chunk.LevelChunk.setBlockState(...)
net.minecraft.world.level.chunk.LevelChunk.replaceWithPacketData(...)
```

Mod 启动阶段会执行 `HookSignatureAudit`。当前代码审计目标为 8 个，其中新增的 `ClientChunkCache.drop(ChunkPos)` 已通过本地 `javap -public -s` 只读确认。

真实客户端 smoke 记录：`26.2-RT-TEST` 已确认当前 8 个 hook 目标全部通过，并观察到延迟 Vulkan RT capability probe：

```text
present=8/8, missing=none
state=VULKAN_RT_CAPABLE
preferred=NVIDIA GeForce RTX 5080 Laptop GPU{type=discrete, api=1.4.341, as=true/true, rtp=true/true, bda=true/true, ready=true}
rtCoreState=READY_FOR_SCENE_UPDATES
nativeBackend=vulkanDevice, device=NVIDIA GeForce RTX 5080 Laptop GPU, queueFamily=0, allocator=0x...
bootstrapBuffer{buffer=0x..., allocation=0x..., size=4096, usage=0xa0022, deviceAddress=0x...}
```

该 smoke 使用 `tools\run_mc_smoke.cmd` 从 HMCL/Fabric version json 解析 classpath 和启动参数，轮询 `latest.log`，并只终止它自己启动的 Java PID。

当前 Mixin 注入只观察，不取消方法、不改参数、不替换返回值。

## 硬件快照

已只读采集到：

```text
CPU: Intel Core Ultra 9 275HX
Logical processors: 24
RAM: about 32 GB
GPU: Intel Graphics
GPU: NVIDIA GeForce RTX 5080 Laptop GPU
```

注意：`wmic` 的 AdapterRAM 对现代 GPU 会截断，不能作为真实 VRAM 依据。

## TornadoVM 判断

TornadoVM 不适合作为本项目核心后端。它可以用于局部 compute 实验，但不能替代 Vulkan RT 所需的：

```text
Vulkan instance / device / swapchain
VK_KHR_acceleration_structure
VK_KHR_ray_tracing_pipeline
shader binding table
ray generation / miss / closest-hit / any-hit shader
explicit synchronization
final present
```

TornadoVM 后续最多用于离线或异步实验，不允许未经 profile 证明就进入 frame-critical renderer path。

## 长期 Renderer Target

```text
Minecraft 26.2 world bridge
  -> renderer-owned scene database
  -> Vulkan 1.3 device / queue / swapchain
  -> VK_KHR_acceleration_structure
  -> VK_KHR_ray_tracing_pipeline
  -> chunk section BLAS / world TLAS
  -> temporal accumulation
  -> denoising
  -> final composite / present
```

## 下一阶段 TODO

1. 在现有 Vulkan logical device / queue / VMA allocator / device-address buffer wrapper 上继续实现 shader module / pipeline layout 前置 wrapper、BLAS/TLAS/frame resource scope；所有 native resource 必须挂入 `RtResourceScope`。
2. 判断复用 Minecraft 26.2 Vulkan surface / final composite 是否可行；如果不能满足 synchronization / descriptor model / present 接管需求，就维持独立 Vulkan RT context 并设计安全 composite 路径。
3. 进入实际世界后验证 frame lifecycle、level render lifecycle、chunk dirty lifecycle、chunk packet replacement 和 chunk unload 运行时计数。
4. 进入可视化 MC 后校准真实 block shape、透明材质、fluid、跨 section 邻接剔除和 chunk unload 运行时计数。

## 严禁事项

- 禁止把反编译 Minecraft 源码写入本项目。
- 禁止默认兼容 Sodium / Iris。
- 禁止在 Mod 初始化阶段贸然创建 Vulkan device。
- 禁止把代理配置写入 Gradle、源码、脚本或文档作为持久配置。
- 禁止超过 30 秒还继续盲等构建。
