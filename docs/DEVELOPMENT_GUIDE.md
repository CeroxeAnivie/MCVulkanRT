# 开发指南

本文件记录长期开发纪律、无人值守测试要求和调试 tips。它是工程执行规则，不是
README，也不是营销说明。

## 用户给出的关键 tips

每隔一段开发时间、每次遇到根因不明的问题、每次准备进入 MC 可视化测试前，都要
回顾以下规则：

- 找根因，不在后续调用链上打补丁纵容错误。
- 多加详细日志、临时 HUD、探针、运行时检测和可回收的诊断开关。
- 不确定时深度查资料、查参考项目、查 Minecraft 26.2 反编译审计结果，不靠盲试。
- 反编译 Minecraft 只能只读审计，不能复制 Mojang 源码进项目。
- 真实 MC 测试必须区分“mod 造成的问题”和“测试环境/vanilla/HMCL/Java 参数造成的问题”。
- 如果内存膨胀由 mod 造成，必须修；如果不是 mod 造成，记录事实后不要乱修。
- 目标不是让 RTCore 名字出现在日志里，而是让用户看到的画面确实来自稳定、完整、
  高性能的 RT 渲染路径。
- 提交粒度要更大：一次完成一批有意义的代码、测试、文档，再提交。
- README/docs 不要每个小粒度都改；每进入约 10% 进度阶段才做一次文档批处理。

## 无人值守 MC 测试规则

用户允许在无人值守时启动 Minecraft 窗口测试，但必须遵守：

- 每次启动必须有硬超时。
- 每次启动结束后必须自动关闭由 smoke harness 启动的 Java PID。
- 不要杀用户无关 Java 进程，特别不要误杀 `WebScreenShare-2.0.1.jar`。
- 默认使用 `-Xmx2G` 作为单 mod 测试上限；发现明显超出时，先判断是不是本 mod
  引起。
- 需要屏幕检查时优先用 screenshot 技能或脚本采集图像，不依赖用户盯着窗口。
- 如果 Codex computer-use 不稳定，不使用它；必要时通过 bounded smoke 和
  `taskkill` 只清理自己启动的 PID。
- 开 MC 时尽量使用小窗口、短时间、明确参数，避免打扰用户。

已验证可用的截图命令：

```bat
powershell -ExecutionPolicy Bypass -File <user-home>\.codex\skills\screenshot\scripts\take_screenshot.ps1 -Mode temp
```

## Visual Output Safety Gate

最新视觉问题的根因不是“RTCore 没有被调用”。事实是：

- RTCore 已经可以创建 Vulkan RT device、BLAS/TLAS、ray tracing pipeline、SBT，并生成
  runtime frame snapshot。
- `RT ACTIVE` 期间出现黑底、切片、闪烁、材质异常，是因为不完整 debug RT world
  frame 被当成完整主世界画面呈现。
- 当前 RT output 还缺完整 sky、terrain layer、transparent/fluid、entities、hand、
  weather、Iris shader-pack phases、final composite 和 Sodium-class render list。

因此 `RtVisualOutputGate` 默认阻止 RT debug frame 替换 vanilla 主世界。RTCore 仍可
运行、记录日志、生成 snapshot，但主画面接管必须满足场景完整性 gate，并且显式打开：

```text
-Dmcvulkanrt.visualOutput.experimental.enabled=true
```

这不是退缩，而是避免把诊断输出误当成正式 renderer。后续真正推进方向是补齐
renderer contract，再逐步放宽 gate。

## 高性能判断规则

“GPU 占用低 + 帧率低”通常说明瓶颈可能在 CPU path、同步、readback、upload pacing、
chunk rebuild 或 debug overlay，而不是 GPU 算不动。排查顺序：

1. 先确认 RTCore 是否真的在执行硬件 Vulkan RT dispatch。
2. 再确认是否命中 GPU-to-GPU present：`gpuSharedReady=true`、`sharedBlits` 增长、
   `sharedCachedBlits` 在重复显示同一 shared frame 时增长、`uploads`/CPU readback 不在
   热路径增长。
3. 确认是否存在每帧 CPU readback、texture upload、`vkQueueWaitIdle` 或 GL/Vulkan
   semaphore 等待把 render thread 串行化。
4. 检查 chunk load 时 section rebuild、BLAS/TLAS rebuild、upload、readback 是否被
   串行化。
5. 检查是否在主线程做了过重的 meshing、logging、allocation 或 defensive copy。
6. 最后再判断 shader/trace 本身是否需要优化。

### Lightweight full-chain diagnostics

`RendererCore` emits a compact but full-chain `rt pipeline status` line after
frame-end work has settled. It is intentionally rate-limited: the first 8 frame
ends are logged, then every `mcvulkanrt.telemetry.pipelineStatusFrameInterval`
frames, with additional slow-frame milestones controlled by
`mcvulkanrt.telemetry.pipelineStatusSlowFrameInterval`. New presentation
failures are logged immediately at warn level.

Use this single line as the first FPS/root-cause index. It includes frame-rate
low/current/average data, hardware pressure, scene event counts, renderer
backlog, material/geometry/mesh cache summaries, RTCore state, scene readiness,
runtime dispatch/readback counts, presentation shared/import/cache/upload
telemetry, and frame-end stage timing. If FPS is low while GPU utilization is
low, compare `frameEndTiming`, `rendererBacklog`, `frameReadbacks`, `uploads`,
`sharedBlits`, and `sharedCachedBlits` before changing shader workload.

GPU-to-GPU 当前是明确的实验路径，不是默认正式 present。启用时至少需要：

```text
-Dmcvulkanrt.presentation.gpuShared.enabled=true
```

做 FPS 上限测试时，先分别记录：

- vanilla/OpenGL 基线 FPS。
- RTCore background dispatch FPS 和 `frameDispatchInterval`。
- GPU shared presentation FPS、`sharedBlits`、`sharedCachedBlits`、`sharedImports`。
- CPU readback/upload 是否为 0 或低频诊断采样。

老式 OpenGL 空场景能跑到上千 FPS，不等于硬件 RT 每帧全场景 trace 应该自然上万。
合理目标是先消灭 CPU readback/upload 和多余同步，确认 GPU shared path 后，再根据
真实瓶颈决定是否降低 ray workload、降低 dispatch interval、复用同帧 blit、或优化 shader。

目标是让 RTX 30 系以上能正确启用，RTX 5080/5090 级硬件能被充分利用，同时保留
RTX 3050、RTX 6000/8000 等两端硬件的诊断可解释性。

## 开发阶段自检

每个阶段结束前至少确认：

- 空输入、越界 section key、非法 material id 不会崩溃。
- Native Vulkan resource 在异常路径也能释放。
- Worker 结果不会在 chunk unload 或 generation 过期后复活。
- 主线程没有引入大批量同步 meshing、readback 或 blocking queue wait。
- 可视化 gate 没有把不完整 debug frame 暴露成正式画面。
- smoke harness 会超时关闭并清理自己启动的 Java PID。
- docs/README 只在阶段性进度节点更新，且 README 不写开发日志。
