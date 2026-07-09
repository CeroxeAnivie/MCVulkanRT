# 参考项目使用规则

本项目会持续参考 `xCollateral/VulkanMod`、`CaffeineMC/Sodium` 和
`IrisShaders/Iris`，但只做只读审计和架构归纳。不要复制对方源码，不要把
参考项目的实现细节未经验证地硬编码进 MCVulkanRT。

每进入一个新的 10% 进度阶段，或遇到渲染正确性/性能根因不明的问题时，先回顾
本文件，再回顾对应参考项目源码。

## 本地参考路径

当前本机临时参考仓库：

```text
<user-home>\AppData\Local\Temp\mcvulkanrt-refs\VulkanMod
<user-home>\AppData\Local\Temp\mcvulkanrt-refs\sodium
<user-home>\AppData\Local\Temp\mcvulkanrt-refs\Iris
```

已观察版本：

```text
VulkanMod: xCollateral/VulkanMod branch 1.21, commit 3adda56
Sodium: CaffeineMC/Sodium observed renderer reference, commit 9d11e9c
Iris: IrisShaders/Iris branch 26.2, commit 3a27f8e
```

## xCollateral/VulkanMod

采纳价值：

- 完整 graphics backend 生命周期。
- framebuffer / render target / blit / present 的所有权边界。
- Vulkan device、queue、swapchain、resource lifetime、staging upload 的工程纪律。
- 说明“替换呈现路径”必须是完整 renderer contract，不能只把 debug image 覆盖到
  主 framebuffer。

限制：

- 当前 MCVulkanRT 的目标是 hardware ray tracing backend，不是单纯 Vulkan raster。
- Minecraft 26.2 smoke 已观察到 Mojang 当前 active backend 仍是 OpenGL：
  `backendClass=com.mojang.blaze3d.opengl.GlDevice`。因此 VulkanMod 的 swapchain
  路径不能直接套用到当前生产路径。

当前执行策略：

- 参考其 backend 生命周期、resource ownership、framebuffer/present 边界。
- 不把 VulkanMod 当作 RT pipeline、BLAS/TLAS、SBT 或 Iris shader-pack 兼容方案。

## CaffeineMC/Sodium

采纳价值：

- Chunk section rebuild scheduling。
- Section visibility、render list、occlusion、chunk streaming 期间的稳定性策略。
- CPU/GPU 上传节奏、避免 chunk load 时同步卡顿的经验。
- 与其他 mod 的兼容预期：外部看起来应当像装了 Sodium。

当前执行策略：

- 作为 invisible chunk、section slice、chunk-load stutter 的首要参考。
- 将 MCVulkanRT 的 renderer-owned scene database 扩展为 Sodium-class visibility /
  rebuild / upload model，而不是只依赖“收到 dirty 就全量重建”。
- 后续建立功能矩阵：section 生命周期、visibility source、occlusion state、upload
  pacing、world reload、resource reload、mod compatibility hooks。

## IrisShaders/Iris

采纳价值：

- Shader-pack 生命周期。
- World rendering phases：gbuffer、shadow、composite、final 等阶段边界。
- Material semantics、uniforms、resource reload、Sodium integration。
- 现有 Iris shader pack 的兼容目标和用户预期。

当前执行策略：

- 作为 GLSL/Iris shader-pack compatibility layer 的首要参考。
- 先归纳 shader-pack 语义和阶段模型，再设计到 RTX material、lighting、temporal
  accumulation、denoise、final composite 的桥接。
- 不在未审计 shader-pack phase 的情况下，把现有画面错误伪装成“RTX 风格”。

## 定期回顾触发点

遇到以下任一情况，必须回顾 tips 和本文件：

- 画面出现黑底、闪烁、色块、坐标轴/相机异常、隐形区块或材质错误。
- 帧率低但 GPU 占用低，怀疑 CPU readback/upload/debug path 成为瓶颈。
- 准备扩大渲染接管范围，例如隐藏 vanilla world、接管 final composite 或 present。
- 准备实现 shader-pack、material、transparent/fluid、sky、entity、hand、weather 任一阶段。
- 准备提交一个新的 10% 进度节点或更新 README/docs。
