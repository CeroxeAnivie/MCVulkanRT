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

## 当前硬性开发规范

以下规则是长期执行约束，不受上下文压缩、换 agent、隔天续跑影响：

- Minecraft 原版渲染语义只以本机 26.2 测试版本为准：
  `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\26.2-RT-TEST.jar`。
  禁止用 1.21.x、Gradle 缓存旧 jar、其它版本目录或记忆里的旧结论替代。
- 已保留的该 jar 全量 CFR 反编译审计目录是：
  `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr`。
  该目录是长期本地参考源，必须保持完整；除非用户明确要求刷新，否则不要删除、覆盖、搬入仓库或重新生成。
- 需要原版结论时，先把 26.2 jar 只读反编译/`javap` 到仓库外临时目录，完整看清
  Minecraft 的输入链路、材质链路、光照链路和呈现语义，再改 RT 路径。不得复制
  Mojang 源码进仓库。
- UE5 工程参考只使用本机源码树 `D:\UnrealEngine-ue5-main`。renderer-core、
  Vulkan RT、GPUScene/材质表、RDG/RHI 生命周期、SBT/geometry segment、
  BLAS/TLAS、descriptor、presentation、frame pacing、fluid/transparent 相关改动，
  都必须先做 UE5 comparison checkpoint：UE5 怎样解决同类问题，MCVulkanRT 为何
  匹配或为何因 Minecraft 语义而偏离。只转译工程模式，禁止复制 UE5 源码。
- 禁止把 vanilla/OpenGL fallback、CPU readback 画面、诊断 debug frame 或“偶尔一帧正常”
  当成 RT 替换成功。正式成功必须是 RT-native 数据链、GPU-to-GPU 呈现、presentation
  gate、测试和用户可见画面同时成立。
- 禁止为了止血做语义回退。看到错误材质、蓝屏、黑格、0 FPS、闪烁、挖方块阴影异常时，
  必须追到 renderer-owned scene data、material table、lighting、BLAS/TLAS、descriptor、
  frame resource、presentation gate 的源头，不能只在 shader 或 smoke 脚本里遮掩。
- 液体是一整类动态材质，不是 water/lava 两个特判。RT 数据链必须保留并测试 fluid state、
  legacy block material、still/flowing material choice、flow vector、surface height、
  tint、UV animation、side/overlay、camera medium、under-fluid visibility、流动几何变化
  和邻接遮挡。新增液体类型时应自然走同一类机制。
- 火、流体、cutout、translucent、leaves/grass/cross-plane、实体、掉落物、手持物、天气、
  粒子和方块刷新都按 Minecraft 动态场景处理。静态 demo 或单帧 toy scene 不能证明修复。
- 光照 parity 必须以 26.2 的 `BlockModelLighter`、`LightCoordsUtil`、packed block/sky
  light、AO、tint、render layer、directional/non-directional baked quad 语义为锚点。
  RT 内部可以用 ray tracing 实现，但用户可见结果必须向原版效果收敛，黑色格子、硬块状
  过渡和挖方块后异常阴影都必须由重型回归测试覆盖。
- 进入 Minecraft 可视 smoke 前，必须先有 MC-like Vulkan RT 重压测试复现并锁住当前失败类。
  测试需要覆盖持续动态方块刷新、流体流动/动画、火动画、材质 revision、光照更新、
  BLAS/TLAS/material table 增量更新、GPU shared presentation、frame pacing 和无 readback
  稳态。
- 当前性能门槛分为两条不可互相替代的证据链：GPU-only RT throughput 必须达到 1000+ FPS
  average 和 500 FPS completed-frame low-window；Minecraft production smoke 的 current、low、
  presentation FPS 均不得低于 500，并且必须无 0 FPS 卡顿、无周期性 2 秒卡 1 秒、fast RT
  warmup、无 steady-state frame readback。任一门槛未满足时都不能作通过结论，也不能启动
  下一轮用户验收 smoke。
- 无人值守 smoke 必须带硬超时，只能清理 harness 自己启动的 Java PID。默认测试版本目录是
  `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST`，部署目标是
  `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar`。
- 上下文快满时，拿到足够事实就先改一批正确代码并跑对应测试，再继续审计。不要把大量阅读
  留到压缩前最后几千 token，导致只能总结不能落地。

## 无人值守 MC 测试规则

用户允许在无人值守时启动 Minecraft 窗口测试，但必须遵守：

- 每次启动必须有硬观察窗口；gate 失败不能提前截断采样。
- 默认在观察窗口结束后保留客户端，不发送任何终止信号。只有显式传入
  `--terminate-launched-client` 时，harness 才能通过自己持有的 `Popen` 句柄回收该进程。
- 不要杀用户无关 Java 进程，特别不要误杀 `WebScreenShare-2.0.1.jar`。
- 默认使用 `-Xmx2G` 作为单 mod 测试上限；发现明显超出时，先判断是不是本 mod
  引起。
- 需要屏幕检查时优先用 screenshot 技能或脚本采集图像，不依赖用户盯着窗口。
- 禁止按进程名或通过 `taskkill` 清理 Java；启动前还必须确认同一 game directory
  没有既有 Minecraft JVM，避免共享 `latest.log` 污染证据。
- 开 MC 时使用项目规定的真实 2560x1440 视口、明确参数和有界观察窗口。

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

## Vulkan Validation + JFR 快速用法

- Vulkan Validation 用于查 descriptor、barrier、image layout、BLAS/TLAS、SBT 和
  native resource 生命周期错误。SDK 位于 `D:\VulkanSDK`，通过
  `-Dmcvulkanrt.validation.enabled=true` 开启；可用
  `-Dmcvulkanrt.validation.logPath=<绝对路径>` 指定 JSONL 文件。
- 先在 `rtNativeMicroSceneSelfTest` 或对应重压测试中开启 Validation。按首个 ERROR/VUID
  追根因，禁止过滤消息或用 Validation 模式的 FPS 作为性能结果。
- `tools/run_mc_smoke.py` 会自动通过 `jcmd` 录制 `settings=profile` JFR，并在输出中打印
  `jfr_artifact=<path>`。JFR 用于查 Render thread、worker、锁等待、native 调用、分配和 GC；
  它不能单独证明 GPU 执行耗时。
- `RendererFrameTransaction` 事件把 frame-end、terrain preparation、bootstrap pump 和
  mesh backfill 的 native admission 统一为 `traceId`；同时记录 publication、descriptor 与
  world TLAS resource epoch。出现 trace gap、rejected transaction 或 JFR data loss 时，先
  判定证据不完整，再判断场景或 GPU 行为。
- 分析 smoke JFR：

```powershell
java .\tools\AnalyzeSmokeJfr.java `
  --jfr '<jfr_artifact 路径>' `
  --log '<本次 latest.log 路径>' `
  --zone Asia/Shanghai `
  --top 30
```

分析器会按首次 RT 接管标记拆分 warmup 与 active 阶段。联合排查时先跑
`Validation + JFR` 查正确性，再用相同场景关闭 Validation 跑 `JFR-only` 判断真实性能；
只在 Validation 轮出现的慢帧不能直接认定为性能回归。

## Nsight 快速用法

- Nsight Systems 位于 `D:\NsightSystems\target-windows-x64\nsys.exe`，用于看 Java
  Render thread、worker、Vulkan queue、fence/semaphore 和 WDDM 时间线。先对 MC-outside
  场景采集 60 秒，不要一开始采完整 Minecraft：

```powershell
$nsys = 'D:\NsightSystems\target-windows-x64\nsys.exe'
New-Item -ItemType Directory -Force .\build\diagnostics | Out-Null
& $nsys profile `
  --trace=vulkan,wddm `
  --vulkan-gpu-workload=batch `
  --sample=process-tree `
  --cpuctxsw=process-tree `
  --duration=60 `
  --output .\build\diagnostics\nsys-rt `
  cmd.exe /d /c '.\gradlew.bat rtNativeMicroSceneSelfTest --no-daemon --console=plain'
```

  用 `D:\NsightSystems\host-windows-x64\nsys-ui.exe` 打开生成的 `.nsys-rep`。Nsight Systems
  采样会改变时序，只用于找 stall，不用于发布 FPS。
- Nsight Graphics 位于 `D:\NsightGraphics\host\windows-test-host-x64\ngfx.exe`，用于看
  单帧 RT dispatch、BLAS/TLAS、descriptor、SBT、shader 和 GPU Trace。启动其 UI 后选择
  `Graphics Capture` 查画面/资源错误，选择 `GPU Trace Profiler` 查 RT GPU 耗时；优先启动
  可复现的 MC-outside hardware self-test，确认后再抓 Minecraft。
- 使用顺序固定为：Validation 清 API 错误 -> JFR 查 Java/GC/锁 -> Nsight Systems 查
  CPU-GPU stall -> Nsight Graphics 查 RT GPU。Nsight 采集产生的 `.nsys-rep`、capture、trace
  和导出文件只放 `build\diagnostics`，不得提交。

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
