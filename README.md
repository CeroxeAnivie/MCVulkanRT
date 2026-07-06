# MCVulkanRT

MCVulkanRT 是面向 Minecraft Java 26.2 的实验性 Fabric Mod，目标是构建 renderer-owned scene database 和硬件级 Vulkan Ray Tracing backend。项目不追求 Sodium / Iris 兼容，也不复用旧 OpenGL shader pipeline；核心方向是独立掌控 world extraction、BLAS/TLAS、ray tracing pipeline、temporal accumulation、denoising 和 final composite。

## 当前能力

- Fabric Loader-only entrypoint，启动阶段不接管 Minecraft 原渲染路径。
- 运行时审计 26.2 关键 hook 签名，Mixin 目前只做观测、计数和 scene database 脏标记。
- Renderer-owned scene database 不持有 Minecraft 对象，只保存稳定 chunk / section key 和不可变 update batch。
- Section voxel snapshot 已经过 palette/RLE material encoding、section-local face proxy 和 triangle CPU staging mesh。
- Section CPU build pipeline 会在后台 worker 中完成 material encoding、geometry proxy 和 triangle mesh 构建，渲染帧只合并仍然有效的 generation 结果。
- 延迟 Vulkan RT capability gate 会检查 Vulkan loader、physical device extension 和 feature bit。
- capability gate 通过后，RTCore 会创建独立 Vulkan logical device / queue / VMA allocator / command pool / device-address buffer，调用 `VK_KHR_acceleration_structure` 构建最小 bootstrap BLAS / TLAS，将 section mesh 分帧构建为 section BLAS cache，在 BLAS 集合稳定后生成 world TLAS，并创建最小 `VK_KHR_ray_tracing_pipeline` / SBT bootstrap。

当前仍未实现完整可视化 renderer：descriptor 绑定、output image、trace dispatch、surface/swapchain 接管、denoising 和 final present 仍在开发中。

## 兼容性目标

目标平台：

- Windows
- Java 25
- Minecraft Java 26.2
- Fabric Loader 0.19.x
- 正确安装 NVIDIA 显卡驱动
- NVIDIA RTX 30 系及以上 GPU

在满足上述硬件与驱动条件时，模组目标行为是通过 hardware RT capability gate，并成功创建 Vulkan RT device、queue、VMA allocator、device-address buffer、BLAS 和 TLAS。失败时必须给出明确诊断，而不是静默降级。

## 架构概览

```text
Minecraft 26.2 world hooks
  -> RenderObservationHooks
  -> renderer-owned SceneDatabase
  -> SectionVoxelSnapshot
  -> AsyncSectionBuildPipeline
  -> SectionEncodedSnapshot
  -> SectionGeometryCache
  -> SectionMeshCache
  -> RendererFrameUpdate
  -> RtCore / GuardedRtCore
  -> VulkanRtDeviceContext
  -> RtCommandContext / RtGpuBuffer / RtAccelerationStructure / RtSectionBlasCache / RtWorldTlasCache
```

长期 renderer target：

```text
Minecraft world bridge
  -> renderer-owned scene database
  -> Vulkan device / queue / frame resources
  -> chunk section BLAS
  -> world TLAS
  -> VK_KHR_ray_tracing_pipeline
  -> shader binding table
  -> temporal accumulation
  -> denoising
  -> final composite / present
```

长期兼容目标：

```text
Sodium / Iris source audit
  -> feature parity model
  -> Iris shader-pack compatibility model
  -> GLSL translation / compatibility layer
  -> RTX backend material and lighting bridge
  -> 3A-style frame pacing, caching, streaming, denoising, and profiling discipline
```

## 构建与验证

优先使用仓库内 Gradle Wrapper：

```bat
gradlew.bat compileJava --no-daemon --offline --console=plain
gradlew.bat sceneDatabaseSelfTest rendererUpdateLoopSelfTest rtCoreSelfTest remapJar --no-daemon --offline --console=plain
```

真实客户端 smoke harness：

```bat
tools\run_mc_smoke.cmd --version-dir "<HMCL 26.2 version dir>" --java "<Java 25 java.exe>" --timeout 70
```

Smoke harness 会从 HMCL/Fabric version json 解析 classpath 和启动参数，并只终止它自己启动的 Java PID。

## 文档

- `docs/ARCHITECTURE.md`：架构边界、所有权规则和事件流。
- `docs/AUDIT-26.2.md`：Minecraft 26.2 只读审计记录。
- `docs/TORNADOVM.md`：TornadoVM 可行性评估。
